package io.github.lutzseverino.cardo.billing.client.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.lutzseverino.cardo.authorization.keycloak.KeycloakClientCredentialsTokenProvider;
import io.github.lutzseverino.cardo.billing.client.BillingEntitlement;
import io.github.lutzseverino.cardo.billing.client.BillingEntitlementStatus;
import io.github.lutzseverino.cardo.billing.client.BillingEntitlementsClient;
import io.github.lutzseverino.cardo.billing.client.http.generated.EntitlementResponse;
import io.github.lutzseverino.cardo.billing.client.http.generated.SetSubscriptionRequest;
import io.github.lutzseverino.cardo.billing.client.http.generated.StartTrialRequest;
import io.github.lutzseverino.cardo.billing.client.http.generated.api.EntitlementsApi;
import io.github.lutzseverino.cardo.common.api.ApiException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class HttpBillingEntitlementsClientTest {

  private final ApplicationContextRunner baseContext =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(BillingClientAutoConfiguration.class))
          .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
          .withBean(
              KeycloakClientCredentialsTokenProvider.class,
              () -> mock(KeycloakClientCredentialsTokenProvider.class));
  private final ApplicationContextRunner context =
      baseContext.withPropertyValues(
          "cardo.billing.client.base-url=http://billing.test/api/v1",
          "cardo.billing.client.service-token-scope=billing");

  @Test
  void autoConfiguresTheStableClientContract() {
    context.run(
        application -> {
          assertThat(application).hasSingleBean(BillingEntitlementsClient.class);
          BillingClientProperties properties = application.getBean(BillingClientProperties.class);
          assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
          assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(2));
          assertThat(properties.serviceTokenScope()).isEqualTo("billing");
        });
  }

  @Test
  void backsOffForACustomClientWithoutHttpProperties() {
    BillingEntitlementsClient customClient = mock(BillingEntitlementsClient.class);

    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(BillingClientAutoConfiguration.class))
        .withBean(BillingEntitlementsClient.class, () -> customClient)
        .run(
            application -> {
              assertThat(application).hasNotFailed().hasSingleBean(BillingEntitlementsClient.class);
              assertThat(application.getBean(BillingEntitlementsClient.class))
                  .isSameAs(customClient);
              assertThat(application).doesNotHaveBean(BillingClientProperties.class);
            });
  }

  @Test
  void rejectsMissingStandardClientPropertiesAtStartup() {
    baseContext.run(application -> assertThat(application).hasFailed());
  }

  @Test
  void bindsClientTimeoutOverrides() {
    context
        .withPropertyValues(
            "cardo.billing.client.connect-timeout=500ms", "cardo.billing.client.read-timeout=3s")
        .run(
            application -> {
              BillingClientProperties properties =
                  application.getBean(BillingClientProperties.class);
              assertThat(properties.connectTimeout()).isEqualTo(Duration.ofMillis(500));
              assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(3));
            });
  }

  @Test
  void rejectsAnUnboundedClientTimeout() {
    context
        .withPropertyValues("cardo.billing.client.read-timeout=0s")
        .run(application -> assertThat(application).hasFailed());
  }

  @Test
  void rejectsMissingAndBlankServiceTokenScopesAtStartup() {
    baseContext
        .withPropertyValues("cardo.billing.client.base-url=http://billing.test/api/v1")
        .run(application -> assertThat(application).hasFailed());
    context
        .withPropertyValues("cardo.billing.client.service-token-scope=  ")
        .run(application -> assertThat(application).hasFailed());
  }

  @Test
  void requestsOnlyTheConfiguredBillingServiceTokenScope() {
    context
        .withPropertyValues("cardo.billing.client.base-url=http://localhost:1/api/v1")
        .run(
            application -> {
              KeycloakClientCredentialsTokenProvider tokens =
                  application.getBean(KeycloakClientCredentialsTokenProvider.class);
              when(tokens.clientCredentialsToken("billing")).thenReturn("billing-token");

              assertThatThrownBy(
                      () ->
                          application
                              .getBean(BillingEntitlementsClient.class)
                              .require(UUID.randomUUID(), "clinic"))
                  .isInstanceOf(RuntimeException.class);
              verify(tokens).clientCredentialsToken("billing");
              verify(tokens, org.mockito.Mockito.never()).clientCredentialsToken();
            });
  }

  @Test
  void registersAutoConfigurationForDiscovery() {
    assertThat(
            ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader())
                .getCandidates())
        .contains(BillingClientAutoConfiguration.class.getName());
  }

  @Test
  void returnsEntitlementAcrossTheGeneratedClientBoundary() {
    EntitlementsApi entitlements = mock(EntitlementsApi.class);
    HttpBillingEntitlementsClient client = new HttpBillingEntitlementsClient(entitlements);
    UUID subjectId = UUID.randomUUID();
    UUID entitlementId = UUID.randomUUID();
    OffsetDateTime createdAt = OffsetDateTime.parse("2026-06-29T05:00:00Z");
    when(entitlements.requireSubjectEntitlement(subjectId, "clinic"))
        .thenReturn(
            new EntitlementResponse()
                .id(entitlementId)
                .subjectId(subjectId)
                .product("clinic")
                .status(EntitlementResponse.StatusEnum.ACTIVE)
                .tenantLimit(3)
                .seatLimit(12)
                .createdAt(createdAt)
                .updatedAt(createdAt.plusHours(1)));

    BillingEntitlement entitlement = client.require(subjectId, "clinic");

    assertThat(entitlement.id()).isEqualTo(entitlementId);
    assertThat(entitlement.subjectId()).isEqualTo(subjectId);
    assertThat(entitlement.product()).isEqualTo("clinic");
    assertThat(entitlement.status()).isEqualTo(BillingEntitlementStatus.ACTIVE);
    assertThat(entitlement.tenantLimit()).isEqualTo(3);
    assertThat(entitlement.seatLimit()).isEqualTo(12);
    assertThat(entitlement.createdAt()).isEqualTo(createdAt);
    assertThat(entitlement.updatedAt()).isEqualTo(createdAt.plusHours(1));
  }

  @Test
  void getsAnEndedTrialAcrossTheGeneratedClientBoundary() {
    EntitlementsApi entitlements = mock(EntitlementsApi.class);
    HttpBillingEntitlementsClient client = new HttpBillingEntitlementsClient(entitlements);
    UUID subjectId = UUID.randomUUID();
    OffsetDateTime createdAt = OffsetDateTime.parse("2026-11-01T09:00:00Z");
    when(entitlements.getSubjectEntitlement(subjectId, "clinic"))
        .thenReturn(
            new EntitlementResponse()
                .id(UUID.randomUUID())
                .subjectId(subjectId)
                .product("clinic")
                .status(EntitlementResponse.StatusEnum.TRIALING)
                .tenantLimit(1)
                .seatLimit(3)
                .trialEndsAt(createdAt.plusDays(14))
                .createdAt(createdAt)
                .updatedAt(createdAt));

    BillingEntitlement entitlement = client.get(subjectId, "clinic");

    verify(entitlements).getSubjectEntitlement(subjectId, "clinic");
    verify(entitlements, org.mockito.Mockito.never())
        .requireSubjectEntitlement(subjectId, "clinic");
    assertThat(entitlement.status()).isEqualTo(BillingEntitlementStatus.TRIALING);
    assertThat(entitlement.trialEndsAt()).isEqualTo(createdAt.plusDays(14));
  }

  @Test
  void getsTheEntitlementWhateverItsStateOverHttp() throws IOException {
    UUID subjectId = UUID.randomUUID();
    AtomicReference<String> request = new AtomicReference<>();
    HttpServer billing =
        billingAnswering(
            200,
            """
            {"id":"%s","subjectId":"%s","product":"clinic","status":"canceled",
             "tenantLimit":1,"seatLimit":3,"currentPeriodEndsAt":"2026-11-01T09:00:00Z",
             "createdAt":"2026-10-01T09:00:00Z","updatedAt":"2026-11-01T09:00:00Z"}
            """
                .formatted(UUID.randomUUID(), subjectId),
            request);
    try {
      clientAgainst(billing)
          .run(
              application -> {
                BillingEntitlement entitlement =
                    tokenedClient(application).get(subjectId, "clinic");

                assertThat(request.get())
                    .isEqualTo(
                        "GET /api/v1/billing/subjects/" + subjectId + "/entitlements/clinic");
                assertThat(entitlement.status()).isEqualTo(BillingEntitlementStatus.CANCELED);
                assertThat(entitlement.currentPeriodEndsAt())
                    .isEqualTo(OffsetDateTime.parse("2026-11-01T09:00:00Z"));
              });
    } finally {
      billing.stop(0);
    }
  }

  @Test
  void refusesASubjectWithoutAnEntitlementWithBillingsNotFound() throws IOException {
    HttpServer billing =
        billingAnswering(
            404,
            """
            {"error":{"code":"entitlement_not_found","message":"Entitlement not found."}}
            """,
            new AtomicReference<>());
    try {
      clientAgainst(billing)
          .run(
              application ->
                  assertThatThrownBy(
                          () -> tokenedClient(application).get(UUID.randomUUID(), "clinic"))
                      .isInstanceOfSatisfying(
                          ApiException.class,
                          error -> {
                            assertThat(error.status()).isEqualTo(404);
                            assertThat(error.code()).isEqualTo("entitlement_not_found");
                          }));
    } finally {
      billing.stop(0);
    }
  }

  private ApplicationContextRunner clientAgainst(HttpServer billing) {
    return context.withPropertyValues(
        "cardo.billing.client.base-url=http://localhost:"
            + billing.getAddress().getPort()
            + "/api/v1");
  }

  private BillingEntitlementsClient tokenedClient(
      org.springframework.context.ApplicationContext application) {
    when(application
            .getBean(KeycloakClientCredentialsTokenProvider.class)
            .clientCredentialsToken("billing"))
        .thenReturn("billing-token");
    return application.getBean(BillingEntitlementsClient.class);
  }

  private HttpServer billingAnswering(int status, String body, AtomicReference<String> request)
      throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/api/v1/billing/subjects/",
        exchange -> {
          request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    return server;
  }

  @Test
  void startsATrialAcrossTheGeneratedClientBoundary() {
    EntitlementsApi entitlements = mock(EntitlementsApi.class);
    HttpBillingEntitlementsClient client = new HttpBillingEntitlementsClient(entitlements);
    UUID subjectId = UUID.randomUUID();
    OffsetDateTime createdAt = OffsetDateTime.parse("2026-11-25T09:00:00Z");
    StartTrialRequest request = new StartTrialRequest().trialDays(14).tenantLimit(1).seatLimit(5);
    when(entitlements.startSubjectTrial(subjectId, "clinic", request))
        .thenReturn(
            new EntitlementResponse()
                .id(UUID.randomUUID())
                .subjectId(subjectId)
                .product("clinic")
                .status(EntitlementResponse.StatusEnum.TRIALING)
                .tenantLimit(1)
                .seatLimit(5)
                .trialEndsAt(createdAt.plusDays(14))
                .createdAt(createdAt)
                .updatedAt(createdAt));

    BillingEntitlement entitlement = client.startTrial(subjectId, "clinic", 14, 1, 5);

    verify(entitlements).startSubjectTrial(subjectId, "clinic", request);
    assertThat(entitlement.status()).isEqualTo(BillingEntitlementStatus.TRIALING);
    assertThat(entitlement.tenantLimit()).isEqualTo(1);
    assertThat(entitlement.seatLimit()).isEqualTo(5);
    assertThat(entitlement.trialEndsAt()).isEqualTo(createdAt.plusDays(14));
  }

  @Test
  void setsASubscriptionAcrossTheGeneratedClientBoundary() {
    EntitlementsApi entitlements = mock(EntitlementsApi.class);
    HttpBillingEntitlementsClient client = new HttpBillingEntitlementsClient(entitlements);
    UUID subjectId = UUID.randomUUID();
    OffsetDateTime createdAt = OffsetDateTime.parse("2026-11-25T09:00:00Z");
    OffsetDateTime periodEndsAt = createdAt.plusMonths(1);
    SetSubscriptionRequest request =
        new SetSubscriptionRequest()
            .status(SetSubscriptionRequest.StatusEnum.PAST_DUE)
            .tenantLimit(2)
            .seatLimit(8)
            .currentPeriodEndsAt(periodEndsAt);
    when(entitlements.setSubjectSubscription(subjectId, "clinic", request))
        .thenReturn(
            new EntitlementResponse()
                .id(UUID.randomUUID())
                .subjectId(subjectId)
                .product("clinic")
                .status(EntitlementResponse.StatusEnum.PAST_DUE)
                .tenantLimit(2)
                .seatLimit(8)
                .currentPeriodEndsAt(periodEndsAt)
                .createdAt(createdAt)
                .updatedAt(createdAt));

    BillingEntitlement entitlement =
        client.setSubscription(
            subjectId, "clinic", BillingEntitlementStatus.PAST_DUE, 2, 8, periodEndsAt);

    verify(entitlements).setSubjectSubscription(subjectId, "clinic", request);
    assertThat(entitlement.status()).isEqualTo(BillingEntitlementStatus.PAST_DUE);
    assertThat(entitlement.tenantLimit()).isEqualTo(2);
    assertThat(entitlement.seatLimit()).isEqualTo(8);
    assertThat(entitlement.currentPeriodEndsAt()).isEqualTo(periodEndsAt);
  }

  @Test
  void refusesToReportATrialingSubscription() {
    HttpBillingEntitlementsClient client =
        new HttpBillingEntitlementsClient(mock(EntitlementsApi.class));

    assertThatThrownBy(
            () ->
                client.setSubscription(
                    UUID.randomUUID(), "clinic", BillingEntitlementStatus.TRIALING, 1, 3, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
