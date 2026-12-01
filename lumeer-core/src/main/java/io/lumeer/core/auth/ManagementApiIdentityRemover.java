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

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import com.auth0.exception.APIException;
import com.auth0.exception.Auth0Exception;
import com.auth0.exception.RateLimitException;
import com.auth0.jwt.JWT;
import com.auth0.jwt.exceptions.JWTDecodeException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.apache.commons.lang3.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

/**
 * Deletes Auth0 identities through the Management API with the backend client.
 * Requests the token itself, keeps its own pace and waits when Auth0 limits the rate of calls.
 * One instance serves one run on one thread.
 */
public class ManagementApiIdentityRemover implements Auth0IdentityRemover {

   public static final String DELETE_PERMISSION = "delete:users";

   private static final Duration DEFAULT_PACE = Duration.ofMillis(500);
   private static final Duration DEFAULT_MAX_RATE_LIMIT_WAIT = Duration.ofMinutes(5);
   private static final long WAIT_STEP_MILLIS = 5_000L;
   private static final long MIN_RATE_LIMIT_WAIT_MILLIS = 1_000L;
   private static final long TOKEN_EXPIRATION_MARGIN_MILLIS = 60_000L;
   private static final int STATUS_UNAUTHORIZED = 401;

   interface Sleeper {
      void sleep(final long millis) throws InterruptedException;
   }

   private final Auth0RemoverConfiguration configuration;
   private final Auth0ManagementGateway gateway;
   private final Clock clock;
   private final Sleeper sleeper;
   private final long paceMillis;
   private final long maxRateLimitWaitMillis;

   private String token;
   private Instant tokenExpiresAt;
   private Instant lastCallAt;

   public ManagementApiIdentityRemover(final Auth0RemoverConfiguration configuration) {
      this(configuration,
            new SdkAuth0ManagementGateway(configuration.getDomain(), configuration.getBackendClientId(), configuration.getBackendClientSecret()),
            Clock.systemUTC(), Thread::sleep, DEFAULT_PACE, DEFAULT_MAX_RATE_LIMIT_WAIT);
   }

   /**
    * @param pace the shortest time between the starts of two delete calls
    * @param maxRateLimitWait the longest time one identity may wait for the rate limit to reset, all its waits together
    */
   ManagementApiIdentityRemover(final Auth0RemoverConfiguration configuration, final Auth0ManagementGateway gateway, final Clock clock, final Sleeper sleeper, final Duration pace, final Duration maxRateLimitWait) {
      this.configuration = configuration;
      this.gateway = gateway;
      this.clock = clock;
      this.sleeper = sleeper;
      this.paceMillis = pace.toMillis();
      this.maxRateLimitWaitMillis = maxRateLimitWait.toMillis();
   }

   @Override
   public void precheck() throws Auth0PrecheckException {
      currentToken();
   }

   @Override
   public Auth0RemovalResult deleteIdentity(final String authId, final Auth0WaitHook waitHook) {
      if (StringUtils.isBlank(authId)) {
         return Auth0RemovalResult.skipped("No Auth0 id.");
      }

      long waitedMillis = 0;
      try {
         while (true) {
            final String currentToken = currentToken();
            try {
               pace();
               gateway.deleteUser(currentToken, authId);
               return Auth0RemovalResult.removed();
            } catch (RateLimitException e) {
               final long waitMillis = Math.max(MIN_RATE_LIMIT_WAIT_MILLIS, e.getReset() * 1000L - clock.millis());
               if (waitedMillis + waitMillis > maxRateLimitWaitMillis) {
                  return Auth0RemovalResult.rateLimited("Auth0 rate limit reached, the wait of " + (waitedMillis + waitMillis) / 1000L
                        + " s is over the limit of " + maxRateLimitWaitMillis / 1000L + " s.");
               }
               waitForRateLimit(waitMillis, waitHook);
               waitedMillis += waitMillis;
               if (!waitHook.mayStillDelete(authId)) {
                  return Auth0RemovalResult.skipped("The identity is in use again.");
               }
            }
         }
      } catch (Auth0PrecheckException e) {
         return Auth0RemovalResult.failed(e.getMessage());
      } catch (APIException e) {
         if (e.getStatusCode() == STATUS_UNAUTHORIZED) {
            token = null;
         }
         return Auth0RemovalResult.failed("Auth0 did not delete the identity: " + describe(e));
      } catch (Auth0Exception e) {
         return Auth0RemovalResult.failed("Auth0 could not be reached: " + describe(e));
      } catch (InterruptedException e) {
         Thread.currentThread().interrupt();
         return Auth0RemovalResult.failed("Interrupted while waiting for Auth0.");
      }
   }

   private void pace() throws InterruptedException {
      if (lastCallAt != null) {
         final long remainingMillis = paceMillis - Duration.between(lastCallAt, clock.instant()).toMillis();
         if (remainingMillis > 0) {
            sleeper.sleep(remainingMillis);
         }
      }
      lastCallAt = clock.instant();
   }

   private void waitForRateLimit(final long waitMillis, final Auth0WaitHook waitHook) throws InterruptedException {
      long remainingMillis = waitMillis;
      while (remainingMillis > 0) {
         waitHook.waiting();
         final long stepMillis = Math.min(remainingMillis, WAIT_STEP_MILLIS);
         sleeper.sleep(stepMillis);
         remainingMillis -= stepMillis;
      }
   }

   private String currentToken() throws Auth0PrecheckException {
      checkConfiguration();

      if (token != null && (tokenExpiresAt == null || clock.instant().plusMillis(TOKEN_EXPIRATION_MARGIN_MILLIS).isBefore(tokenExpiresAt))) {
         return token;
      }
      token = null;

      final String newToken;
      try {
         newToken = gateway.requestManagementToken();
      } catch (Auth0Exception e) {
         throw new Auth0PrecheckException("Unable to get the Auth0 Management API token: " + describe(e));
      }

      final DecodedJWT jwt;
      try {
         jwt = JWT.decode(newToken);
      } catch (JWTDecodeException | NullPointerException e) {
         // the reason may quote parts of the token, so it is left out
         throw new Auth0PrecheckException("The Auth0 Management API token cannot be read.");
      }

      final String scope = jwt.getClaim("scope").asString();
      if (scope == null || !Arrays.asList(scope.trim().split("\\s+")).contains(DELETE_PERMISSION)) {
         throw new Auth0PrecheckException("The Auth0 backend client lacks the permission " + DELETE_PERMISSION + " for the Management API.");
      }

      tokenExpiresAt = jwt.getExpiresAtAsInstant();
      token = newToken;

      return token;
   }

   private void checkConfiguration() throws Auth0PrecheckException {
      if (!configuration.isDeletionEnabled()) {
         throw new Auth0PrecheckException("Deleting Auth0 identities is not enabled. Set the configuration key "
               + DefaultConfigurationProducer.USER_CLEANUP_AUTH0_DELETE + " to true, only on the engine that owns the Auth0 tenant.");
      }
      if (StringUtils.isBlank(configuration.getDomain())) {
         throw new Auth0PrecheckException("The Auth0 domain is not configured.");
      }
      if (StringUtils.isBlank(configuration.getBackendClientId())) {
         throw new Auth0PrecheckException("The Auth0 backend client id is not configured.");
      }
      if (StringUtils.isBlank(configuration.getBackendClientSecret())) {
         throw new Auth0PrecheckException("The Auth0 backend client secret is not configured.");
      }
   }

   private static String describe(final Auth0Exception e) {
      if (e instanceof APIException) {
         final APIException apiException = (APIException) e;
         final String description = apiException.getDescription() != null ? apiException.getDescription() : apiException.getMessage();
         return "status " + apiException.getStatusCode()
               + (apiException.getError() != null ? " " + apiException.getError() : "")
               + ": " + description;
      }

      return e.getCause() != null && e.getCause().getMessage() != null
            ? e.getMessage() + " (" + e.getCause().getMessage() + ")"
            : e.getMessage();
   }
}
