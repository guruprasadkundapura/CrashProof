package dev.crashproof.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
public class PaymentClient {
    private final String chargesUrl;

    public PaymentClient(@Value("${crashproof.fake-payment-port}") int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid fake payment port");
        }
        chargesUrl = "http://127.0.0.1:" + port + "/charges/";
    }

    public UUID charge(String orderId, long amountPaise) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(chargesUrl + orderId))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "text/plain")
                .header("Idempotency-Key", orderId)
                .POST(HttpRequest.BodyPublishers.ofString(Long.toString(amountPaise)))
                .build();
        try (var client = HttpClient.newBuilder()
                .proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201) {
                throw new IOException("Fake payment returned HTTP " + response.statusCode());
            }
            return UUID.fromString(response.body());
        }
    }
}
