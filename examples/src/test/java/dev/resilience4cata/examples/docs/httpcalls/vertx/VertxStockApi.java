package dev.resilience4cata.examples.docs.httpcalls.vertx;

// tag::http-calls-vertx-implementation[]
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ClientError;
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ServerError;
import io.vertx.core.Future;
import io.vertx.ext.web.client.WebClient;
import java.util.concurrent.CompletionStage;

public final class VertxStockApi implements StockApi {
    private final WebClient web;

    public VertxStockApi(WebClient web) {
        this.web = web;
    }

    @Override
    public CompletionStage<Integer> stock(String sku) {
        return web.get("/stock/" + sku)
                .timeout(1_000)   // below @Timeout: cancelling the stage does not stop a Vert.x request
                .send()
                .compose(response -> {
                    int status = response.statusCode();
                    if (status >= 500 || status == 429) {
                        return Future.<Integer>failedFuture(new ServerError(status));
                    }
                    if (status >= 400) {
                        return Future.<Integer>failedFuture(new ClientError(status));
                    }
                    return Future.succeededFuture(Integer.parseInt(response.bodyAsString().trim()));
                })
                .toCompletionStage();
    }
}
// end::http-calls-vertx-implementation[]
