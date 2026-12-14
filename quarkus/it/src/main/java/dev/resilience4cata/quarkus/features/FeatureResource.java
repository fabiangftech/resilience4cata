package dev.resilience4cata.quarkus.features;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.concurrent.CompletionStage;

/**
 * One endpoint per feature bean. Methods that return a value run on worker threads (Quarkus REST's default for
 * blocking signatures); those that return a {@code CompletionStage} run on the event loop. Failures and rejections
 * become statuses through {@link ResilienceExceptionMappers}. The {@code /features/partner} routes let a test of the
 * packaged application drive {@link PartnerApi}.
 */
@Path("/features")
@Produces(MediaType.TEXT_PLAIN)
public class FeatureResource {

    @Inject
    ExchangeRates rates;

    @Inject
    ShippingQuotes shipping;

    @Inject
    SmsGateway sms;

    @Inject
    ReportRenderer reports;

    @Inject
    ProductSearch search;

    @Inject
    Forecasts forecasts;

    @Inject
    ProductCatalog catalog;

    @Inject
    Recommendations recommendations;

    @Inject
    Inventory inventory;

    @Inject
    TaxRates taxes;

    @Inject
    FxQuotes fx;

    @Inject
    DeliveryEstimates delivery;

    @Inject
    PushNotifications push;

    @Inject
    ExportJobs exports;

    @Inject
    GeoLookup geo;

    @Inject
    ParcelTracking tracking;

    @Inject
    PriceQuotes prices;

    @Inject
    Reviews reviews;

    @Inject
    PartnerApi partner;

    @GET
    @Path("/rates/{currency}")
    public String rate(@PathParam("currency") String currency) {
        return rates.rate(currency);
    }

    @GET
    @Path("/shipping/{zip}")
    public String shipping(@PathParam("zip") String zip) {
        return shipping.quote(zip);
    }

    @POST
    @Path("/sms/{phone}")
    public String sms(@PathParam("phone") String phone) {
        return sms.send(phone);
    }

    @GET
    @Path("/reports/{id}")
    public String report(@PathParam("id") String id) {
        return reports.render(id);
    }

    @GET
    @Path("/search/{query}")
    public String search(@PathParam("query") String query) {
        return search.search(query);
    }

    // tag::quarkus-feature-timeout-endpoints[]
    @GET
    @Path("/forecast/{city}")
    public String today(@PathParam("city") String city) {               // blocking: a worker thread
        return forecasts.today(city);
    }

    @GET
    @Path("/forecast/{city}/week")
    public CompletionStage<String> week(@PathParam("city") String city) { // a stage: the event loop
        return forecasts.week(city);
    }
    // end::quarkus-feature-timeout-endpoints[]

    @GET
    @Path("/products/{sku}")
    public CompletionStage<String> product(@PathParam("sku") String sku) {
        return catalog.product(sku);
    }

    @GET
    @Path("/recommendations/{user}")
    public String recommendations(@PathParam("user") String user) {
        return recommendations.forUser(user);
    }

    @GET
    @Path("/stock/{sku}")
    public String stock(@PathParam("sku") String sku) {
        return inventory.stock(sku);
    }

    @POST
    @Path("/reservations/{sku}")
    public String reserve(@PathParam("sku") String sku) {
        return inventory.reserve(sku);
    }

    @GET
    @Path("/taxes/{country}")
    public String tax(@PathParam("country") String country) {
        return taxes.rate(country);
    }

    @GET
    @Path("/fx/{pair}")
    public String fx(@PathParam("pair") String pair) {
        return fx.quote(pair);
    }

    @GET
    @Path("/delivery/{zip}")
    public String delivery(@PathParam("zip") String zip) {
        return delivery.estimate(zip);
    }

    @POST
    @Path("/push/{device}")
    public String push(@PathParam("device") String device) {
        return push.push(device);
    }

    @POST
    @Path("/exports/{id}")
    public String export(@PathParam("id") String id) {
        return exports.export(id);
    }

    @GET
    @Path("/geo/{address}")
    public String geo(@PathParam("address") String address) {
        return geo.locate(address);
    }

    @GET
    @Path("/tracking/{parcel}")
    public String tracking(@PathParam("parcel") String parcel) {
        return tracking.track(parcel);
    }

    @GET
    @Path("/prices/{sku}")
    public CompletionStage<String> price(@PathParam("sku") String sku) {
        return prices.price(sku);
    }

    @GET
    @Path("/reviews/{sku}")
    public String reviews(@PathParam("sku") String sku) {
        return reviews.forProduct(sku);
    }

    @POST
    @Path("/partner/reset")
    public String reset() {
        partner.reset();
        return "reset";
    }

    @POST
    @Path("/partner/fail/{count}")
    public String fail(@PathParam("count") int count) {
        partner.fail(count);
        return "failing " + count;
    }

    @POST
    @Path("/partner/unanswered/{count}")
    public String unanswered(@PathParam("count") int count) {
        partner.leaveUnanswered(count);
        return "unanswered " + count;
    }

    @POST
    @Path("/partner/hold")
    public String hold() {
        partner.hold();
        return "holding";
    }

    @POST
    @Path("/partner/release")
    public String release() {
        partner.release();
        return "released";
    }

    @GET
    @Path("/partner/held")
    public String held() {
        return Integer.toString(partner.held());
    }

    @GET
    @Path("/partner/calls")
    public String calls() {
        return Integer.toString(partner.calls());
    }
}
