package org.cyclops.integratedrest.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import org.cyclops.cyclopscore.gametest.GameTest;
import org.cyclops.integrateddynamics.api.evaluate.variable.IValue;
import org.cyclops.integrateddynamics.core.evaluate.variable.ValueTypeInteger;
import org.cyclops.integrateddynamics.core.evaluate.variable.ValueTypes;
import org.cyclops.integratedrest.GeneralConfig;
import org.cyclops.integratedrest.RegistryEntries;
import org.cyclops.integratedrest.blockentity.BlockEntityHttp;

import javax.annotation.Nullable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Game tests that send real requests to the running HTTP server.
 */
public class GameTestsHttpServer {

    public static final String TEMPLATE_EMPTY = "integratedrest:empty10";
    // Ticks run faster than real time here, while HTTP latency is wall-clock bound.
    public static final int TIMEOUT = 1200;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    public static final BlockPos POS = BlockPos.ZERO.offset(2, 0, 2);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(REQUEST_TIMEOUT)
        .proxy(HttpClient.Builder.NO_PROXY)
        .build();

    private static CompletableFuture<HttpResponse<String>> request(String path, @Nullable String postBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + GeneralConfig.apiPort + "/" + path))
            .timeout(REQUEST_TIMEOUT);
        if (postBody != null) {
            builder.POST(HttpRequest.BodyPublishers.ofString(postBody));
        }
        return CLIENT.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject awaitResponse(GameTestHelper helper, CompletableFuture<HttpResponse<String>> future, int expectedStatus) {
        if (!future.isDone()) {
            throw helper.assertionException(Component.literal("Response not received yet"));
        }
        HttpResponse<String> response;
        try {
            response = future.join();
        } catch (CompletionException e) {
            throw helper.assertionException(Component.literal("Request failed: " + e.getCause()));
        }
        if (response.statusCode() != expectedStatus) {
            throw helper.assertionException(Component.literal("Expected status " + expectedStatus + " for " + response.uri() + " but got " + response.statusCode() + ": " + response.body()));
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    @GameTest(template = TEMPLATE_EMPTY, timeoutTicks = TIMEOUT)
    public void testHttpServerRegistryEndpoints(GameTestHelper helper) {
        List<String> paths = List.of(
            "",
            "network",
            "registry/item/minecraft/stone",
            "registry/block/minecraft/stone",
            "registry/fluid/minecraft/water",
            "registry/mod/integratedrest",
            "registry/part/integrateddynamics/display_panel",
            "registry/aspect",
            "registry/value/integrateddynamics/integer"
        );
        List<CompletableFuture<HttpResponse<String>>> responses = paths.stream().map(path -> request(path, null)).toList();
        CompletableFuture<HttpResponse<String>> notFound = request("doesnotexist", null);

        helper.succeedWhen(() -> {
            for (CompletableFuture<HttpResponse<String>> response : responses) {
                helper.assertTrue(awaitResponse(helper, response, 200).has("@context"), Component.literal("Response has no @context"));
            }
            helper.assertTrue(awaitResponse(helper, notFound, 404).has("error"), Component.literal("404 response has no error"));
        });
    }

    @GameTest(template = TEMPLATE_EMPTY, timeoutTicks = TIMEOUT)
    public void testHttpServerProxyPostValue(GameTestHelper helper) {
        helper.setBlock(POS, RegistryEntries.BLOCK_HTTP.value());
        BlockEntityHttp blockEntity = helper.getBlockEntity(POS, BlockEntityHttp.class);
        blockEntity.generateNewProxyId();
        blockEntity.setValueType(ValueTypes.INTEGER);
        String path = "networkElement/integratedrest/http/" + blockEntity.getProxyId();

        CompletableFuture<HttpResponse<String>> get = request(path, null);
        CompletableFuture<HttpResponse<String>> post = request(path, "{\"value\": 42}");

        helper.succeedWhen(() -> {
            JsonObject getResponse = awaitResponse(helper, get, 200);
            helper.assertTrue(getResponse.has("http://www.w3.org/ns/ldp#inbox"), Component.literal("GET response has no inbox"));
            awaitResponse(helper, post, 200);
            IValue value = ((BlockEntityHttp.HttpVariableAdapter) blockEntity.getVariable(null)).getValueRaw();
            helper.assertValueEqual(value, ValueTypeInteger.ValueInteger.of(42), Component.literal("HTTP proxy value"));
        });
    }

    @GameTest(template = TEMPLATE_EMPTY, timeoutTicks = TIMEOUT)
    public void testHttpServerProxyPostInvalidType(GameTestHelper helper) {
        helper.setBlock(POS, RegistryEntries.BLOCK_HTTP.value());
        BlockEntityHttp blockEntity = helper.getBlockEntity(POS, BlockEntityHttp.class);
        blockEntity.generateNewProxyId();
        blockEntity.setValueType(ValueTypes.INTEGER);

        CompletableFuture<HttpResponse<String>> post = request("networkElement/integratedrest/http/" + blockEntity.getProxyId(), "{\"value\": \"text\"}");

        helper.succeedWhen(() -> {
            helper.assertTrue(awaitResponse(helper, post, 400).has("error"), Component.literal("400 response has no error"));
            IValue value = ((BlockEntityHttp.HttpVariableAdapter) blockEntity.getVariable(null)).getValueRaw();
            helper.assertValueEqual(value, ValueTypeInteger.ValueInteger.of(0), Component.literal("HTTP proxy value"));
        });
    }

}
