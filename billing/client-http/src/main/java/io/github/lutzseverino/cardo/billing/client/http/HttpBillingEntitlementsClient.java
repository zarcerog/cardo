package io.github.lutzseverino.cardo.billing.client.http;

import io.github.lutzseverino.cardo.billing.client.BillingEntitlement;
import io.github.lutzseverino.cardo.billing.client.BillingEntitlementStatus;
import io.github.lutzseverino.cardo.billing.client.BillingEntitlementsClient;
import io.github.lutzseverino.cardo.billing.client.http.generated.EntitlementResponse;
import io.github.lutzseverino.cardo.billing.client.http.generated.SetSubscriptionRequest;
import io.github.lutzseverino.cardo.billing.client.http.generated.StartTrialRequest;
import io.github.lutzseverino.cardo.billing.client.http.generated.api.EntitlementsApi;
import java.time.OffsetDateTime;
import java.util.UUID;

final class HttpBillingEntitlementsClient implements BillingEntitlementsClient {

  private final EntitlementsApi entitlements;

  HttpBillingEntitlementsClient(EntitlementsApi entitlements) {
    this.entitlements = entitlements;
  }

  @Override
  public BillingEntitlement require(UUID subjectId, String product) {
    return toEntitlement(entitlements.requireSubjectEntitlement(subjectId, product));
  }

  @Override
  public BillingEntitlement get(UUID subjectId, String product) {
    return toEntitlement(entitlements.getSubjectEntitlement(subjectId, product));
  }

  @Override
  public BillingEntitlement startTrial(
      UUID subjectId, String product, int trialDays, int tenantLimit, int seatLimit) {
    return toEntitlement(
        entitlements.startSubjectTrial(
            subjectId,
            product,
            new StartTrialRequest()
                .trialDays(trialDays)
                .tenantLimit(tenantLimit)
                .seatLimit(seatLimit)));
  }

  @Override
  public BillingEntitlement setSubscription(
      UUID subjectId,
      String product,
      BillingEntitlementStatus status,
      int tenantLimit,
      int seatLimit,
      OffsetDateTime currentPeriodEndsAt) {
    return toEntitlement(
        entitlements.setSubjectSubscription(
            subjectId,
            product,
            new SetSubscriptionRequest()
                .status(toSubscriptionStatus(status))
                .tenantLimit(tenantLimit)
                .seatLimit(seatLimit)
                .currentPeriodEndsAt(currentPeriodEndsAt)));
  }

  private SetSubscriptionRequest.StatusEnum toSubscriptionStatus(BillingEntitlementStatus status) {
    return switch (status) {
      case ACTIVE -> SetSubscriptionRequest.StatusEnum.ACTIVE;
      case PAST_DUE -> SetSubscriptionRequest.StatusEnum.PAST_DUE;
      case CANCELED -> SetSubscriptionRequest.StatusEnum.CANCELED;
      case TRIALING ->
          throw new IllegalArgumentException("A paid subscription cannot be trialing.");
    };
  }

  private BillingEntitlement toEntitlement(EntitlementResponse response) {
    return new BillingEntitlement(
        response.getId(),
        response.getSubjectId(),
        response.getProduct(),
        toStatus(response.getStatus()),
        response.getTenantLimit(),
        response.getSeatLimit(),
        response.getTrialEndsAt(),
        response.getCurrentPeriodEndsAt(),
        response.getCreatedAt(),
        response.getUpdatedAt());
  }

  private BillingEntitlementStatus toStatus(EntitlementResponse.StatusEnum status) {
    return switch (status) {
      case ACTIVE -> BillingEntitlementStatus.ACTIVE;
      case TRIALING -> BillingEntitlementStatus.TRIALING;
      case PAST_DUE -> BillingEntitlementStatus.PAST_DUE;
      case CANCELED -> BillingEntitlementStatus.CANCELED;
    };
  }
}
