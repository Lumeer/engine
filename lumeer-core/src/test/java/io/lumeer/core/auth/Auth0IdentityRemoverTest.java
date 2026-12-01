/*
 * Lumeer: Modern Data Definition and Processing Platform
 *
 * Copyright (C) since 2017 Lumeer.io, s.r.o. and/or its affiliates.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package io.lumeer.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import com.auth0.exception.APIException;
import com.auth0.exception.Auth0Exception;
import com.auth0.exception.RateLimitException;
import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * The Auth0 identity remover on a fake gateway, clock and sleeper. Nothing here reaches Auth0.
 */
public class Auth0IdentityRemoverTest {

   private static final String DOMAIN = "tenant.example.com";
   private static final String CLIENT_ID = "backend-client";
   private static final String CLIENT_SECRET = "backend-client-secret-value";
   private static final String AUTH_ID = "auth0|5f0000000000000000000001";
   private static final String OTHER_AUTH_ID = "google-oauth2|100000000000000000001";
   private static final Instant START = Instant.parse("2026-12-01T10:00:00Z");
   private static final Duration PACE = Duration.ofMillis(500);
   private static final Duration MAX_WAIT = Duration.ofMinutes(5);

   private FakeClock clock;
   private FakeGateway gateway;
   private FakeHook hook;
   private List<Long> sleeps;

   @BeforeEach
   public void setUp() {
      clock = new FakeClock(START);
      gateway = new FakeGateway();
      hook = new FakeHook();
      sleeps = new ArrayList<>();
   }

   @Test
   public void precheckPassesWithDeletePermission() {
      gateway.tokens.add(token("read:users delete:users", START.plusSeconds(3600)));

      assertThatCode(() -> remover(enabled()).precheck()).doesNotThrowAnyException();
      assertThat(gateway.tokenRequests).isEqualTo(1);
      assertThat(gateway.deletedIds).isEmpty();
   }

   @Test
   public void precheckFailsWithoutDeletePermission() {
      gateway.tokens.add(token("read:users update:users", START.plusSeconds(3600)));

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("delete:users");
   }

   @Test
   public void precheckFailsWhenScopeOnlyResemblesThePermission() {
      gateway.tokens.add(token("delete:users_app_metadata", START.plusSeconds(3600)));

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("delete:users");
   }

   @Test
   public void precheckFailsWhenTokenHasNoScope() {
      gateway.tokens.add(token(null, START.plusSeconds(3600)));

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("delete:users");
   }

   @Test
   public void precheckFailsWhenTokenCannotBeObtained() {
      gateway.tokens.add(new APIException(Map.of("error", "access_denied", "error_description", "Unauthorized"), 401));

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("401")
            .hasMessageContaining("Unauthorized");
   }

   @Test
   public void precheckFailsWhenTokenRequestHasNetworkError() {
      gateway.tokens.add(new Auth0Exception("Failed to execute request", new IOException("connection refused")));

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("connection refused");
   }

   @Test
   public void precheckFailsWhenTokenIsNotReadable() {
      gateway.tokens.add("not-a-jwt");

      assertThatThrownBy(() -> remover(enabled()).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain("not-a-jwt"));
   }

   @Test
   public void precheckFailsWhenConfigurationIsMissing() {
      assertThatThrownBy(() -> remover(new Auth0RemoverConfiguration(" ", CLIENT_ID, CLIENT_SECRET, false, true)).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("domain");
      assertThatThrownBy(() -> remover(new Auth0RemoverConfiguration(DOMAIN, null, CLIENT_SECRET, false, true)).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("client id");
      assertThatThrownBy(() -> remover(new Auth0RemoverConfiguration(DOMAIN, CLIENT_ID, "", false, true)).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining("client secret");
      assertThat(gateway.tokenRequests).isZero();
   }

   @Test
   public void precheckFailsWhenEnablingKeyIsOff() {
      assertThatThrownBy(() -> remover(new Auth0RemoverConfiguration(DOMAIN, CLIENT_ID, CLIENT_SECRET, false, false)).precheck())
            .isInstanceOf(Auth0PrecheckException.class)
            .hasMessageContaining(DefaultConfigurationProducer.USER_CLEANUP_AUTH0_DELETE);
      assertThat(gateway.tokenRequests).isZero();
   }

   @Test
   public void enablingKeyHasItsName() {
      assertThat(DefaultConfigurationProducer.USER_CLEANUP_AUTH0_DELETE).isEqualTo("user_cleanup_auth0_delete");
   }

   @Test
   public void deleteWithoutEnablingKeyFailsAndMakesNoCall() {
      final Auth0RemovalResult result = remover(new Auth0RemoverConfiguration(DOMAIN, CLIENT_ID, CLIENT_SECRET, false, false)).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.getMessage()).contains(DefaultConfigurationProducer.USER_CLEANUP_AUTH0_DELETE);
      assertThat(gateway.tokenRequests).isZero();
      assertThat(gateway.deletedIds).isEmpty();
   }

   @Test
   public void successfulDeleteReturnsRemoved() throws Exception {
      final String token = validToken();
      gateway.tokens.add(token);
      final Auth0IdentityRemover remover = remover(enabled());
      remover.precheck();

      final Auth0RemovalResult result = remover.deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(result.getMessage()).isNull();
      assertThat(result.isRateLimited()).isFalse();
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID);
      assertThat(gateway.usedTokens).containsExactly(token);
      assertThat(gateway.tokenRequests).isEqualTo(1);
      assertThat(hook.ticks).isZero();
      assertThat(hook.asked).isEmpty();
   }

   @Test
   public void deleteRequestsTheTokenWhenPrecheckWasNotCalled() {
      gateway.tokens.add(validToken());

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(gateway.tokenRequests).isEqualTo(1);
   }

   @Test
   public void rateLimitWaitsUntilResetThenRepeats() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(30).getEpochSecond()));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID, AUTH_ID);
      assertThat(gateway.callTimes.get(1)).isEqualTo(START.plusSeconds(30));
      assertThat(sleeps.stream().mapToLong(Long::longValue).sum()).isEqualTo(30_000L);
      assertThat(hook.ticks).isGreaterThanOrEqualTo(1);
      assertThat(hook.asked).containsExactly(AUTH_ID);
   }

   @Test
   public void longRateLimitWaitSavesProgressRepeatedly() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(60).getEpochSecond()));

      remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(hook.ticks).isGreaterThan(1);
      assertThat(sleeps).allSatisfy(sleep -> assertThat(sleep).isLessThanOrEqualTo(10_000L));
   }

   @Test
   public void rateLimitWithoutResetTimeWaitsBriefly() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(-1, -1, -1));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(sleeps.stream().mapToLong(Long::longValue).sum()).isEqualTo(1_000L);
      assertThat(hook.ticks).isEqualTo(1);
   }

   @Test
   public void rateLimitWaitOverTheCapFails() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(600).getEpochSecond()));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.isRateLimited()).isTrue();
      assertThat(result.getMessage()).contains("rate limit");
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID);
      assertThat(sleeps).isEmpty();
      assertThat(hook.asked).isEmpty();
   }

   @Test
   public void repeatedRateLimitsFailOnceTheirWaitsExceedTheCap() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(200).getEpochSecond()));
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(400).getEpochSecond()));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.isRateLimited()).isTrue();
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID, AUTH_ID);
      assertThat(sleeps.stream().mapToLong(Long::longValue).sum()).isEqualTo(200_000L);
   }

   @Test
   public void identityInUseAgainAfterWaitIsSkippedWithoutRepeat() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new RateLimitException(10, 0, START.plusSeconds(30).getEpochSecond()));
      hook.mayDelete = false;

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.SKIPPED);
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID);
      assertThat(hook.asked).containsExactly(AUTH_ID);
   }

   @Test
   public void apiErrorReturnsFailedWithStatusAndDescription() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new APIException(Map.of("error", "Forbidden", "message", "Insufficient scope"), 403));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.isRateLimited()).isFalse();
      assertThat(result.getMessage()).contains("403").contains("Insufficient scope");
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID);
   }

   @Test
   public void networkErrorReturnsFailed() {
      gateway.tokens.add(validToken());
      gateway.deletes.add(new Auth0Exception("Failed to execute request", new IOException("connection reset")));

      final Auth0RemovalResult result = remover(enabled()).deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.isRateLimited()).isFalse();
      assertThat(result.getMessage()).contains("connection reset");
   }

   @Test
   public void consecutiveDeletesAreSpacedByThePace() {
      gateway.tokens.add(validToken());
      final Auth0IdentityRemover remover = remover(enabled());

      remover.deleteIdentity(AUTH_ID, hook);
      clock.advance(120);
      remover.deleteIdentity(OTHER_AUTH_ID, hook);

      assertThat(sleeps).containsExactly(380L);
      assertThat(Duration.between(gateway.callTimes.get(0), gateway.callTimes.get(1))).isEqualTo(PACE);
      assertThat(hook.ticks).isZero();
   }

   @Test
   public void deletesFurtherApartThanThePaceDoNotSleep() {
      gateway.tokens.add(validToken());
      final Auth0IdentityRemover remover = remover(enabled());

      remover.deleteIdentity(AUTH_ID, hook);
      clock.advance(800);
      remover.deleteIdentity(OTHER_AUTH_ID, hook);

      assertThat(sleeps).isEmpty();
   }

   @Test
   public void nullOrBlankIdIsSkippedWithoutCall() {
      final Auth0IdentityRemover remover = remover(enabled());

      assertThat(remover.deleteIdentity(null, hook).getStatus()).isEqualTo(Auth0RemovalResult.Status.SKIPPED);
      assertThat(remover.deleteIdentity("", hook).getStatus()).isEqualTo(Auth0RemovalResult.Status.SKIPPED);
      assertThat(remover.deleteIdentity("  ", hook).getStatus()).isEqualTo(Auth0RemovalResult.Status.SKIPPED);
      assertThat(gateway.tokenRequests).isZero();
      assertThat(gateway.deletedIds).isEmpty();
   }

   @Test
   public void expiredTokenIsRefreshedBeforeTheCall() {
      final String first = token("delete:users", START.plusSeconds(3600));
      final String second = token("delete:users", START.plusSeconds(3 * 3600));
      gateway.tokens.add(first);
      gateway.tokens.add(second);
      final Auth0IdentityRemover remover = remover(enabled());

      remover.deleteIdentity(AUTH_ID, hook);
      clock.advance(Duration.ofMinutes(59).plusSeconds(30).toMillis());
      final Auth0RemovalResult result = remover.deleteIdentity(OTHER_AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(gateway.tokenRequests).isEqualTo(2);
      assertThat(gateway.usedTokens).containsExactly(first, second);
   }

   @Test
   public void refreshedTokenWithoutPermissionFailsWithoutCall() {
      gateway.tokens.add(token("delete:users", START.plusSeconds(3600)));
      gateway.tokens.add(token("read:users", START.plusSeconds(3 * 3600)));
      final Auth0IdentityRemover remover = remover(enabled());

      remover.deleteIdentity(AUTH_ID, hook);
      clock.advance(Duration.ofHours(2).toMillis());
      final Auth0RemovalResult result = remover.deleteIdentity(OTHER_AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(result.getMessage()).contains("delete:users");
      assertThat(gateway.deletedIds).containsExactly(AUTH_ID);
   }

   @Test
   public void rejectedTokenIsRequestedAgainForTheNextIdentity() {
      final String first = validToken();
      final String second = token("delete:users", START.plusSeconds(7200));
      gateway.tokens.add(first);
      gateway.tokens.add(second);
      gateway.deletes.add(new APIException(Map.of("error", "Unauthorized", "message", "Invalid token"), 401));
      final Auth0IdentityRemover remover = remover(enabled());

      final Auth0RemovalResult rejected = remover.deleteIdentity(AUTH_ID, hook);
      final Auth0RemovalResult next = remover.deleteIdentity(OTHER_AUTH_ID, hook);

      assertThat(rejected.getStatus()).isEqualTo(Auth0RemovalResult.Status.FAILED);
      assertThat(rejected.getMessage()).contains("401");
      assertThat(next.getStatus()).isEqualTo(Auth0RemovalResult.Status.REMOVED);
      assertThat(gateway.usedTokens).containsExactly(first, second);
   }

   @Test
   public void messagesNeverCarryTheTokenOrTheSecret() {
      final String token = token("read:users", START.plusSeconds(3600));
      gateway.tokens.add(token);
      final Auth0RemoverConfiguration configuration = enabled();

      assertThatThrownBy(() -> remover(configuration).precheck())
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain(token).doesNotContain(CLIENT_SECRET));
      assertThat(configuration.toString()).doesNotContain(CLIENT_SECRET);
   }

   @Test
   public void disabledImplementationSkipsAndMakesNoCall() {
      final Auth0IdentityRemover remover = new DisabledAuth0IdentityRemover();

      assertThatCode(remover::precheck).doesNotThrowAnyException();
      final Auth0RemovalResult result = remover.deleteIdentity(AUTH_ID, hook);

      assertThat(result.getStatus()).isEqualTo(Auth0RemovalResult.Status.SKIPPED);
      assertThat(hook.ticks).isZero();
      assertThat(hook.asked).isEmpty();
   }

   @Test
   public void factoryPicksDisabledOnlyForSecurityOff() {
      assertThat(Auth0IdentityRemover.forConfiguration(new Auth0RemoverConfiguration(null, null, null, true, false)))
            .isInstanceOf(DisabledAuth0IdentityRemover.class);
      assertThat(Auth0IdentityRemover.forConfiguration(new Auth0RemoverConfiguration(DOMAIN, CLIENT_ID, CLIENT_SECRET, true, true)))
            .isInstanceOf(DisabledAuth0IdentityRemover.class);
      assertThat(Auth0IdentityRemover.forConfiguration(enabled()))
            .isInstanceOf(ManagementApiIdentityRemover.class);
   }

   @Test
   public void factoryDoesNotDisableOnMissingConfiguration() {
      final Auth0IdentityRemover remover = Auth0IdentityRemover.forConfiguration(new Auth0RemoverConfiguration(null, null, null, false, true));

      assertThat(remover).isInstanceOf(ManagementApiIdentityRemover.class);
      assertThatThrownBy(remover::precheck).isInstanceOf(Auth0PrecheckException.class);
   }

   private Auth0RemoverConfiguration enabled() {
      return new Auth0RemoverConfiguration(DOMAIN, CLIENT_ID, CLIENT_SECRET, false, true);
   }

   private Auth0IdentityRemover remover(final Auth0RemoverConfiguration configuration) {
      return new ManagementApiIdentityRemover(configuration, gateway, clock, millis -> {
         sleeps.add(millis);
         clock.advance(millis);
      }, PACE, MAX_WAIT);
   }

   private String validToken() {
      return token("read:users delete:users", START.plusSeconds(3600));
   }

   private static String token(final String scope, final Instant expiresAt) {
      final JWTCreator.Builder builder = JWT.create().withIssuer("https://" + DOMAIN + "/").withExpiresAt(expiresAt);
      if (scope != null) {
         builder.withClaim("scope", scope);
      }
      return builder.sign(Algorithm.HMAC256("test-signing-key"));
   }

   private static final class FakeClock extends Clock {

      private Instant now;

      private FakeClock(final Instant now) {
         this.now = now;
      }

      private void advance(final long millis) {
         now = now.plusMillis(millis);
      }

      @Override
      public ZoneId getZone() {
         return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(final ZoneId zone) {
         return this;
      }

      @Override
      public Instant instant() {
         return now;
      }
   }

   private final class FakeGateway implements Auth0ManagementGateway {

      private final Deque<Object> tokens = new ArrayDeque<>();
      private final Deque<Auth0Exception> deletes = new ArrayDeque<>();
      private final List<String> deletedIds = new ArrayList<>();
      private final List<String> usedTokens = new ArrayList<>();
      private final List<Instant> callTimes = new ArrayList<>();
      private int tokenRequests = 0;

      @Override
      public String requestManagementToken() throws Auth0Exception {
         tokenRequests++;
         final Object next = tokens.remove();
         if (next instanceof Auth0Exception) {
            throw (Auth0Exception) next;
         }
         return (String) next;
      }

      @Override
      public void deleteUser(final String token, final String authId) throws Auth0Exception {
         deletedIds.add(authId);
         usedTokens.add(token);
         callTimes.add(clock.instant());
         final Auth0Exception failure = deletes.poll();
         if (failure != null) {
            throw failure;
         }
      }
   }

   private static final class FakeHook implements Auth0WaitHook {

      private final List<String> asked = new ArrayList<>();
      private int ticks = 0;
      private boolean mayDelete = true;

      @Override
      public void waiting() {
         ticks++;
      }

      @Override
      public boolean mayStillDelete(final String authId) {
         asked.add(authId);
         return mayDelete;
      }
   }
}
