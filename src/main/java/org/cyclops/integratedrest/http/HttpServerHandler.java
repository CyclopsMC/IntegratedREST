package org.cyclops.integratedrest.http;

import com.google.common.collect.Lists;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.*;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.apache.logging.log4j.Level;
import org.apache.commons.lang3.ArrayUtils;
import org.cyclops.integratedrest.IntegratedRest;
import org.cyclops.integratedrest.Uris;
import org.cyclops.integratedrest.api.http.request.IRequestHandler;
import org.cyclops.integratedrest.http.request.RequestHandlers;

import java.util.List;

/**
 * A handler for HTTP requests.
 * @author rubensworks
 */
public class HttpServerHandler extends SimpleChannelInboundHandler<Object> {

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
        ctx.flush();
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, Object message) throws Exception {
        if (message instanceof HttpRequest) {
            HttpRequest request = (HttpRequest) message;

            if (HttpUtil.is100ContinueExpected(request)) {
                FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE);
                context.write(response);
            }

            JsonObject responseObject = new JsonObject();
            responseObject.addProperty("@context", Uris.IT + "context.jsonld");

            String[] path = request.uri().substring(1).split("/");
            List<String[]> paths = Lists.newArrayList();
            while (path.length > 1) {
                paths.add(path);
                String prefix = path[0];
                path = ArrayUtils.subarray(path, 1, path.length);
                path[0] = prefix + '/' + path[0];
            }
            paths.add(path);
            paths = Lists.reverse(paths); // Longest match first

            IRequestHandler requestHandler = null;
            for (String[] pathArray : paths) {
                requestHandler = RequestHandlers.REGISTRY.getHandler(pathArray[0]);
                if (requestHandler != null) {
                    path = pathArray;
                    break;
                }
            }

            if (requestHandler == null) {
                respond(context, request, responseObject, HttpResponseStatus.NOT_FOUND);
                return;
            }

            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server == null) {
                responseObject.addProperty("error", "The server is not running.");
                respond(context, request, responseObject, HttpResponseStatus.SERVICE_UNAVAILABLE);
                return;
            }

            // Handlers read world state, so they must run on the server thread.
            IRequestHandler handler = requestHandler;
            String[] handlerPath = ArrayUtils.subarray(path, 1, path.length);
            ReferenceCountUtil.retain(request);
            server.execute(() -> {
                HttpResponseStatus responseStatus;
                try {
                    responseStatus = handler.handle(handlerPath, request, responseObject);
                } catch (RuntimeException e) {
                    IntegratedRest.clog(Level.ERROR, "Failed to handle request " + request.uri() + ": " + e.getMessage());
                    responseObject.addProperty("error", "An internal error occurred.");
                    responseStatus = HttpResponseStatus.INTERNAL_SERVER_ERROR;
                }
                try {
                    respond(context, request, responseObject, responseStatus);
                } finally {
                    ReferenceCountUtil.release(request);
                }
            });
        }
    }

    private void respond(ChannelHandlerContext context, HttpRequest request, JsonObject responseObject,
                         HttpResponseStatus responseStatus) {
        if (responseStatus == HttpResponseStatus.NOT_FOUND) {
            responseObject.addProperty("error", "Resource was not found.");
        }

        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        String responseString = gson.toJson(responseObject) + "\n";
        if (!writeResponse(request, context, responseString, responseStatus)) {
            // If keep-alive is off, close the connection once the content is fully written.
            context.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
        } else {
            context.flush();
        }
    }

    private boolean writeResponse(HttpRequest request, ChannelHandlerContext context, String responseString,
                                  HttpResponseStatus responseStatus) {
        // Decide whether to close the connection or not.
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        // Build the response object.
        FullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, responseStatus,
                Unpooled.copiedBuffer(responseString, CharsetUtil.UTF_8));

        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/ld+json");
        // allow CORS access from everywhere so that i.e. fetch() works
        response.headers().set(HttpHeaderNames.ACCESS_CONTROL_ALLOW_ORIGIN, "*");

        if (keepAlive) {
            // Add 'Content-Length' header only for a keep-alive connection.
            response.headers().set(HttpHeaderNames.CONTENT_LENGTH, response.content().readableBytes());
            // Add keep alive header as per:
            // - http://www.w3.org/Protocols/HTTP/1.1/draft-ietf-http-v11-spec-01.html#Connection
            response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaders.Values.KEEP_ALIVE);
        }

        // Write the response.
        context.write(response);

        return keepAlive;
    }
}
