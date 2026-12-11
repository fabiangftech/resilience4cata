package dev.resilience4cata.quarkus.deployment;

import dev.resilience4cata.quarkus.runtime.devui.ResilienceJsonRpcService;
import io.quarkus.deployment.IsLocalDevelopment;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.devui.spi.JsonRPCProvidersBuildItem;
import io.quarkus.devui.spi.page.CardPageBuildItem;
import io.quarkus.devui.spi.page.Page;

/**
 * The resilience4cata card of the Dev UI ({@code /q/dev-ui}), in dev mode only: both build steps run only under
 * {@link IsLocalDevelopment}, so a production build has neither the card nor the JsonRPC bean. The page
 * ({@code dev-ui/qwc-resilience4cata-policies.js}) shows the registry's snapshot, refreshed every two seconds
 * while it is visible, and lets the developer force open, disable or reset a circuit breaker. The events page
 * ({@code dev-ui/qwc-resilience4cata-events.js}) shows the last events of each instance, kept with
 * {@code quarkus.resilience4cata.events.buffer-size} above 0.
 */
public class ResilienceDevUiProcessor {

    /** The guide's Dev UI section. */
    static final String GUIDE = "https://resilience4cata.dev/en/guides/quarkus-observability#dev-ui";

    /** Creates the processor; Quarkus instantiates it. */
    public ResilienceDevUiProcessor() {
    }

    @BuildStep(onlyIf = IsLocalDevelopment.class)
    CardPageBuildItem card() {
        CardPageBuildItem card = new CardPageBuildItem();
        card.addPage(Page.webComponentPageBuilder()
                .title("Policies")
                .icon("font-awesome-solid:shield-halved")
                .componentLink("qwc-resilience4cata-policies.js")
                .dynamicLabelJsonRPCMethodName("getInstanceCount"));
        card.addPage(Page.webComponentPageBuilder()
                .title("Events")
                .icon("font-awesome-solid:list")
                .componentLink("qwc-resilience4cata-events.js"));
        card.addPage(Page.externalPageBuilder("Guide")
                .icon("font-awesome-solid:book")
                .url(GUIDE, GUIDE)
                .isHtmlContent()
                .doNotEmbed());
        return card;
    }

    @BuildStep(onlyIf = IsLocalDevelopment.class)
    JsonRPCProvidersBuildItem jsonRpc() {
        return new JsonRPCProvidersBuildItem(ResilienceJsonRpcService.class);
    }
}
