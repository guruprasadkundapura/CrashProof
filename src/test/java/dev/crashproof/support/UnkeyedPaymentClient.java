package dev.crashproof.support;

import dev.crashproof.payment.PaymentClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/** Only the deliberately broken child JVMs register this client. */
@Primary
final class UnkeyedPaymentClient extends PaymentClient {
    private final URI charges;

    UnkeyedPaymentClient(@Value("${crashproof.fake-payment-port}") int port) {
        super(port);
        charges = URI.create("http://127.0.0.1:" + port + "/charges/");
    }

    @Override
    public UUID charge(String orderId, long amountPaise) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(charges.resolve(orderId))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(Long.toString(amountPaise)))
                .build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201) {
                throw new IOException("Fake payment returned HTTP " + response.statusCode());
            }
            return UUID.fromString(response.body());
        }
    }
}
