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
package io.lumeer.core.facade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.SessionTokenResponse;
import io.lumeer.api.model.TokenResponse;
import io.lumeer.core.auth.Auth0TokenGateway;
import io.lumeer.core.auth.AuthSettings;
import io.lumeer.core.auth.RefreshCookie;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import com.auth0.exception.APIException;
import com.auth0.exception.Auth0Exception;
import com.auth0.exception.RateLimitException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * The contract of the auth endpoints on a fake Auth0 gateway and a fixed clock. Nothing here reaches Auth0.
 */
public class AuthFacadeTest {

   private static final String COOKIE_NAME = "__Host-lumeer_rt";
   private static final String KEY = "unit-test-signing-key-0123456789";
   private static final String APP = "https://app.example.com";
   private static final String OTHER = "https://other.example.com";

   private static final String CODE = "authCODE-4f9a_Xyz123";
   private static final String VERIFIER = "pkceVERIFIER-0a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r";
   private static final String ACCESS = "eyACCESS.token-one.sig";
   private static final String ACCESS_2 = "eyACCESS.token-two.sig";
   private static final String REFRESH = "rtREFRESH-token-one-93jd";
   private static final String REFRESH_2 = "rtREFRESH-token-two-55kq";
   private static final String LEGACY = "rtLEGACY-token-zero-17ab";
   private static final long EXPIRES_IN = 600;

   private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
   private static final long NOW_S = NOW.getEpochSecond();
   private static final long DAY = 24 * 60 * 60;

   private final RefreshCookie cookies = new RefreshCookie(COOKIE_NAME, true, Duration.ofMinutes(30), Duration.ofDays(30), KEY);

   private final List<String> logLines = new ArrayList<>();
   private final Handler logHandler = new Handler() {
      @Override
      public void publish(final LogRecord record) {
         logLines.add(record.getMessage());
         if (record.getThrown() != null) {
            logLines.add(String.valueOf(record.getThrown()));
         }
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
   };

   private FakeGateway gateway;
   private DefaultConfigurationProducer configuration;
   private AuthFacade facade;
   private int cookieReads;

   @BeforeEach
   public void setUp() throws Exception {
      gateway = new FakeGateway();
      configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get("signing_secret")).thenReturn(KEY);
      when(configuration.get("cors_allowed_origins")).thenReturn(APP + ", http://localhost:7000");
      when(configuration.get("cors_enforce")).thenReturn("true");

      facade = new AuthFacade();
      set(facade, "tokenGateway", gateway);
      set(facade, "clock", Clock.fixed(NOW, ZoneOffset.UTC));
      startNode();

      cookieReads = 0;
      Logger.getLogger(AuthFacade.class.getName()).addHandler(logHandler);
   }

   @AfterEach
   public void tearDown() {
      Logger.getLogger(AuthFacade.class.getName()).removeHandler(logHandler);
   }

   // the settings are read once per node, a changed configuration needs a new one
   private void startNode() throws Exception {
      set(facade, "authSettings", new AuthSettings(configuration));
   }

   // ---- exchange, new shape

   @Test
   public void newShapeExchangeSetsSessionCookieAndReturnsNoRefreshToken() throws Exception {
      gateway.answers.add(tokens(ACCESS, REFRESH));

      final AuthFacade.Answer answer = facade.exchangeCode(newShape(null), null, "{\"code\": \"" + CODE + "\"}");

      assertThat(answer.getStatus()).isEqualTo(200);
      assertThat(answer.getEntity()).isInstanceOf(SessionTokenResponse.class);
      final SessionTokenResponse body = (SessionTokenResponse) answer.getEntity();
      assertThat(body.getAccessToken()).isEqualTo(ACCESS);
      assertThat(body.getExpiresIn()).isEqualTo(EXPIRES_IN);
      assertThat(body.getTokenType()).isEqualTo("Bearer");
      assertThat(body.isPersistent()).isFalse();
      final String json = new ObjectMapper().writeValueAsString(body);
      assertThat(json).doesNotContain(REFRESH).doesNotContainIgnoringCase("refresh");
      assertThat(new ObjectMapper().readTree(json).fieldNames()).toIterable().containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn", "persistent");

      final String setCookie = answer.getSetCookie();
      assertThat(setCookie).startsWith(COOKIE_NAME + "=");
      assertThat(attributes(setCookie)).containsExactlyInAnyOrder("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(setCookie.toLowerCase()).doesNotContain("domain").doesNotContain("max-age");
      final RefreshCookie.Session session = session(answer);
      assertThat(session.getRefreshToken()).isEqualTo(REFRESH);
      assertThat(session.isPersistent()).isFalse();
      assertThat(session.getIssuedAt()).isEqualTo(NOW_S);
      assertThat(session.getLastRefresh()).isEqualTo(NOW_S);
      assertThat(answer.isInvalidateSession()).isFalse();
      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null");
   }

   @Test
   public void exchangePassesVerifierOnlyWhenGiven() {
      gateway.answers.add(tokens(ACCESS, REFRESH));
      gateway.answers.add(tokens(ACCESS, REFRESH));
      gateway.answers.add(tokens(ACCESS, REFRESH));

      facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\",\"codeVerifier\":\"" + VERIFIER + "\"}");
      facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\"}");
      facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\",\"codeVerifier\":\"\"}");

      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":" + VERIFIER, "exchange:" + CODE + ":null", "exchange:" + CODE + ":null");
   }

   @Test
   public void newShapeExchangeFromUnlistedOriginIsRefused() {
      final String body = "{\"code\":\"" + CODE + "\"}";

      for (final AuthFacade.Call call : Arrays.asList(
            call("1", OTHER, null, null), call("1", OTHER, "same-site", null), call("1", OTHER, "cross-site", null),
            call("1", null, null, null), call("1", "null", null, null), call("1", null, "same-site", null))) {
         final AuthFacade.Answer answer = facade.exchangeCode(call, null, body);

         assertThat(answer.getStatus()).isEqualTo(403);
         assertThat(code(answer)).isEqualTo("csrf_refused");
         assertThat(answer.getSetCookie()).isNull();
      }
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   @Test
   public void exchangeWithBodyButWithoutCustomHeaderIsOldShapeAndRefused() {
      // without the header the body is never read: no code in the query string means a bad request
      final AuthFacade.Answer answer = facade.exchangeCode(oldShape(cookies.encode(session(REFRESH, true, NOW_S, NOW_S))), null, "{\"code\":\"" + CODE + "\"}");

      assertThat(answer.getStatus()).isEqualTo(400);
      assertThat(answer.getSetCookie()).isNull();
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   @Test
   public void newShapeExchangeWithoutCodeIsBadRequest() {
      for (final String body : new String[] { null, "", "{}", "{\"code\":\"\"}", "{\"code\":null}", "{\"code\":{\"a\":1}}", "not json", "[\"" + CODE + "\"]", "{\"code\":\"" + CODE }) {
         // a code in the query string is not used by the new shape
         final AuthFacade.Answer answer = facade.exchangeCode(newShape(null), CODE, body);

         assertThat(answer.getStatus()).as(String.valueOf(body)).isEqualTo(400);
         assertThat(code(answer)).isEqualTo("invalid_request");
         assertThat(answer.getSetCookie()).isNull();
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void exchangeWhileCookieExistsRevokesOldTokenOnlyAfterNewOneIsIssued() {
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      final String oldCookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 60));

      final AuthFacade.Answer answer = facade.exchangeCode(newShape(oldCookie), null, "{\"code\":\"" + CODE + "\"}");

      assertThat(answer.getStatus()).isEqualTo(200);
      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null", "revoke:" + REFRESH);
      assertThat(session(answer).getRefreshToken()).isEqualTo(REFRESH_2);
      // a new login starts as a browser session with its own lifetime
      assertThat(session(answer).isPersistent()).isFalse();
      assertThat(session(answer).getIssuedAt()).isEqualTo(NOW_S);
   }

   @Test
   public void failedExchangeLeavesOldCookieAndTokenAlone() {
      final String oldCookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 60));

      gateway.answers.add(new APIException(Map.of("error", "invalid_grant", "error_description", "Invalid authorization code"), 403));
      final AuthFacade.Answer invalid = facade.exchangeCode(newShape(oldCookie), null, "{\"code\":\"" + CODE + "\"}");
      assertThat(invalid.getStatus()).isEqualTo(400);
      assertThat(code(invalid)).isEqualTo("exchange_failed");
      assertThat(invalid.getSetCookie()).isNull();

      gateway.answers.add(new Auth0Exception("Failed to execute request", new SocketTimeoutException("timeout")));
      final AuthFacade.Answer unavailable = facade.exchangeCode(newShape(oldCookie), null, "{\"code\":\"" + CODE + "\"}");
      assertThat(unavailable.getStatus()).isEqualTo(503);
      assertThat(code(unavailable)).isEqualTo("upstream_unavailable");
      assertThat(unavailable.getSetCookie()).isNull();

      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null", "exchange:" + CODE + ":null");
   }

   @Test
   public void exchangeSucceedsEvenWhenOldTokenCannotBeRevokedOrRead() {
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      gateway.answers.add(new Auth0Exception("Failed to execute request", new IOException("connection reset")));
      final AuthFacade.Answer revokeFailed = facade.exchangeCode(newShape(cookies.encode(session(REFRESH, false, NOW_S, NOW_S))), null, "{\"code\":\"" + CODE + "\"}");
      assertThat(revokeFailed.getStatus()).isEqualTo(200);
      assertThat(session(revokeFailed).getRefreshToken()).isEqualTo(REFRESH_2);

      gateway.calls.clear();
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      final AuthFacade.Answer unreadable = facade.exchangeCode(newShape("v1.garbage"), null, "{\"code\":\"" + CODE + "\"}");
      assertThat(unreadable.getStatus()).isEqualTo(200);
      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null");
   }

   @Test
   public void exchangeDoesNotRevokeTheTokenItJustGot() {
      gateway.answers.add(tokens(ACCESS_2, REFRESH));

      facade.exchangeCode(newShape(cookies.encode(session(REFRESH, false, NOW_S, NOW_S))), null, "{\"code\":\"" + CODE + "\"}");

      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null");
   }

   @Test
   public void exchangeWithoutRefreshTokenFromAuth0SetsNoCookie() {
      gateway.answers.add(tokens(ACCESS, null));

      final AuthFacade.Answer answer = facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\"}");

      assertThat(answer.getStatus()).isEqualTo(500);
      assertThat(code(answer)).isEqualTo("no_refresh_token");
      assertThat(answer.getSetCookie()).isNull();
   }

   // ---- session type

   @Test
   public void sessionTypeReissuesCookieAsPersistentAndBack() {
      final String sessionCookie = cookies.encode(session(REFRESH, false, NOW_S - 10 * DAY, NOW_S - 60));

      final AuthFacade.Answer persistent = facade.sessionType(newShape(sessionCookie), "{\"persistent\": true}");

      assertThat(persistent.getStatus()).isEqualTo(200);
      assertThat(((Map<?, ?>) persistent.getEntity()).get("persistent")).isEqualTo(true);
      assertThat(maxAge(persistent.getSetCookie())).isEqualTo(20 * DAY).isLessThanOrEqualTo(30 * DAY);
      assertThat(attributes(persistent.getSetCookie())).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(session(persistent).isPersistent()).isTrue();
      assertThat(session(persistent).getRefreshToken()).isEqualTo(REFRESH);
      assertThat(session(persistent).getIssuedAt()).isEqualTo(NOW_S - 10 * DAY);
      assertThat(session(persistent).getLastRefresh()).isEqualTo(NOW_S - 60);

      final AuthFacade.Answer back = facade.sessionType(newShape(value(persistent)), "{\"persistent\":false}");

      assertThat(back.getStatus()).isEqualTo(200);
      assertThat(((Map<?, ?>) back.getEntity()).get("persistent")).isEqualTo(false);
      assertThat(back.getSetCookie().toLowerCase()).doesNotContain("max-age");
      assertThat(session(back).isPersistent()).isFalse();
      assertThat(session(back).getRefreshToken()).isEqualTo(REFRESH);
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void sessionTypeNeedsValidSessionAndBody() {
      final String valid = cookies.encode(session(REFRESH, false, NOW_S, NOW_S));

      final AuthFacade.Answer noCookie = facade.sessionType(newShape(null), "{\"persistent\":true}");
      assertThat(noCookie.getStatus()).isEqualTo(401);
      assertThat(code(noCookie)).isEqualTo("no_session");
      assertThat(noCookie.getSetCookie()).isNull();

      final AuthFacade.Answer tampered = facade.sessionType(newShape(valid.replaceFirst("^v1\\.0\\.", "v1.1.")), "{\"persistent\":true}");
      assertThat(tampered.getStatus()).isEqualTo(401);
      assertThat(code(tampered)).isEqualTo("session_invalid");
      assertThat(maxAge(tampered.getSetCookie())).isZero();

      // an expired browser session cannot be turned into a persistent one
      final String inactive = cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - 2 * 60 * 60));
      final AuthFacade.Answer expired = facade.sessionType(newShape(inactive), "{\"persistent\":true}");
      assertThat(expired.getStatus()).isEqualTo(401);
      assertThat(code(expired)).isEqualTo("session_invalid");
      assertThat(maxAge(expired.getSetCookie())).isZero();
      // only a refresh revokes the token of a session that timed out
      assertThat(gateway.calls).isEmpty();

      for (final String body : new String[] { null, "", "{}", "{\"persistent\":\"yes\"}", "{\"persistent\":1}", "true", "{" }) {
         final AuthFacade.Answer bad = facade.sessionType(newShape(valid), body);
         assertThat(bad.getStatus()).as(String.valueOf(body)).isEqualTo(400);
         assertThat(bad.getSetCookie()).isNull();
      }

      final AuthFacade.Answer noHeader = facade.sessionType(oldShape(valid), "{\"persistent\":true}");
      assertThat(noHeader.getStatus()).isEqualTo(403);
      assertThat(noHeader.getSetCookie()).isNull();
      final AuthFacade.Answer unlisted = facade.sessionType(call("1", OTHER, "same-site", valid), "{\"persistent\":true}");
      assertThat(unlisted.getStatus()).isEqualTo(403);
      assertThat(unlisted.getSetCookie()).isNull();
   }

   // ---- refresh, new shape

   @Test
   public void refreshReturnsNewAccessTokenAndReissuesCookieWithRotatedToken() throws Exception {
      for (final boolean persistent : new boolean[] { true, false }) {
         gateway.calls.clear();
         gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
         final String cookie = cookies.encode(session(REFRESH, persistent, NOW_S - 3 * DAY, NOW_S - 300));

         final AuthFacade.Answer answer = facade.refresh(newShape(cookie), null);

         assertThat(answer.getStatus()).isEqualTo(200);
         final SessionTokenResponse body = (SessionTokenResponse) answer.getEntity();
         assertThat(body.getAccessToken()).isEqualTo(ACCESS_2);
         assertThat(body.getExpiresIn()).isEqualTo(EXPIRES_IN);
         assertThat(body.isPersistent()).isEqualTo(persistent);
         assertThat(new ObjectMapper().writeValueAsString(body)).doesNotContain(REFRESH_2).doesNotContain(REFRESH).doesNotContainIgnoringCase("refresh");

         final RefreshCookie.Session session = session(answer);
         assertThat(session.getRefreshToken()).isEqualTo(REFRESH_2);
         assertThat(session.isPersistent()).isEqualTo(persistent);
         assertThat(session.getIssuedAt()).isEqualTo(NOW_S - 3 * DAY);
         assertThat(session.getLastRefresh()).isEqualTo(NOW_S);
         if (persistent) {
            assertThat(maxAge(answer.getSetCookie())).isEqualTo(27 * DAY);
         } else {
            assertThat(answer.getSetCookie().toLowerCase()).doesNotContain("max-age");
         }
         assertThat(attributes(answer.getSetCookie())).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
         assertThat(gateway.calls).containsExactly("refresh:" + REFRESH);
         assertThat(answer.isInvalidateSession()).isFalse();
      }
   }

   @Test
   public void refreshKeepsTheTokenWhenAuth0DoesNotRotate() {
      gateway.answers.add(tokens(ACCESS_2, null));

      final AuthFacade.Answer answer = facade.refresh(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))), null);

      assertThat(answer.getStatus()).isEqualTo(200);
      assertThat(session(answer).getRefreshToken()).isEqualTo(REFRESH);
      assertThat(session(answer).getLastRefresh()).isEqualTo(NOW_S);
   }

   @Test
   public void refreshWithoutCookieIsNoSessionWithoutAuth0Call() {
      for (final String cookie : new String[] { null, "" }) {
         final AuthFacade.Answer answer = facade.refresh(newShape(cookie), null);

         assertThat(answer.getStatus()).isEqualTo(401);
         assertThat(code(answer)).isEqualTo("no_session");
         assertThat(answer.getSetCookie()).isNull();
         assertThat(answer.isInvalidateSession()).isFalse();
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void refreshIgnoresTokenInQueryStringInNewShape() {
      final AuthFacade.Answer answer = facade.refresh(newShape(null), LEGACY);

      assertThat(answer.getStatus()).isEqualTo(401);
      assertThat(code(answer)).isEqualTo("no_session");
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void refreshRefusedByAuth0IsSessionInvalidAndClearsCookie() {
      final List<Auth0Exception> refusals = Arrays.asList(
            new APIException(Map.of("error", "invalid_grant", "error_description", "Unknown or invalid refresh token."), 403),
            new APIException(Map.of("error", "invalid_grant", "error_description", "Refresh token was revoked."), 400),
            new APIException(Map.of("error", "access_denied", "error_description", "user is blocked"), 403),
            new APIException(Map.of("error", "unauthorized", "error_description", "user is blocked"), 401));

      for (final Auth0Exception refusal : refusals) {
         gateway.answers.add(refusal);

         final AuthFacade.Answer answer = facade.refresh(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))), null);

         assertThat(answer.getStatus()).isEqualTo(401);
         assertThat(code(answer)).isEqualTo("session_invalid");
         assertThat(answer.getSetCookie()).startsWith(COOKIE_NAME + "=;");
         assertThat(maxAge(answer.getSetCookie())).isZero();
      }
   }

   @Test
   public void refreshFailingUpstreamIsUnavailableAndLeavesCookieUntouched() {
      final List<Exception> failures = Arrays.asList(
            new Auth0Exception("Failed to execute request", new SocketTimeoutException("timeout")),
            new Auth0Exception("Failed to execute request", new IOException("connection refused")),
            new Auth0Exception("Failed to parse the response"),
            new APIException(Map.of("error", "server_error"), 500),
            new APIException(Map.of("error", "temporarily_unavailable"), 503),
            new APIException("<html>Bad Gateway</html>", 502, null),
            new RateLimitException(10, 0, 1_800_000_000L),
            new APIException(Map.of("error", "too_many_requests"), 429),
            // a broken client configuration must not sign anybody out
            new APIException(Map.of("error", "invalid_client"), 401),
            new APIException(Map.of("error", "unauthorized_client"), 403),
            new APIException(Map.of("error", "invalid_request"), 400),
            new IllegalStateException("unexpected"));

      for (final Exception failure : failures) {
         gateway.answers.add(failure);

         final AuthFacade.Answer answer = facade.refresh(newShape(cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - 300))), null);

         assertThat(answer.getStatus()).as(String.valueOf(failure)).isEqualTo(503);
         assertThat(code(answer)).isEqualTo("upstream_unavailable");
         assertThat(answer.getSetCookie()).isNull();
         assertThat(answer.isInvalidateSession()).isFalse();
      }
      assertThat(gateway.calls).hasSize(failures.size());
   }

   @Test
   public void cookieDrivenRefreshFromUnlistedOriginIsRefused() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      for (final AuthFacade.Call call : Arrays.asList(
            call("1", OTHER, null, cookie), call("1", OTHER, "same-site", cookie), call("1", OTHER, "cross-site", cookie),
            call("1", null, null, cookie), call("1", null, "none", cookie), call("1", "null", "cross-site", cookie))) {
         final AuthFacade.Answer answer = facade.refresh(call, null);

         assertThat(answer.getStatus()).isEqualTo(403);
         assertThat(code(answer)).isEqualTo("csrf_refused");
         assertThat(answer.getSetCookie()).isNull();
      }
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   @Test
   public void cookieDrivenRefreshWithoutCustomHeaderNeverUsesTheCookie() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      // without the header it is the old shape, which has no token here
      final AuthFacade.Answer answer = facade.refresh(call(null, APP, "same-origin", cookie), null);

      assertThat(answer.getStatus()).isEqualTo(400);
      assertThat(answer.getSetCookie()).isNull();
      assertThat(String.valueOf(answer.getEntity())).doesNotContain(REFRESH);
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   @Test
   public void refreshFromSameSiteWithAllowListedOriginIsAccepted() {
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      assertThat(facade.refresh(call("1", "http://localhost:7000", "same-site", cookie), null).getStatus()).isEqualTo(200);
      assertThat(facade.refresh(call("1", null, "same-origin", cookie), null).getStatus()).isEqualTo(200);
   }

   @Test
   public void tamperedOrMalformedCookieIsSessionInvalid() {
      final String valid = cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - 300));
      final String foreign = new RefreshCookie(COOKIE_NAME, true, Duration.ofMinutes(30), Duration.ofDays(30), KEY + "x").encode(session(REFRESH, false, NOW_S - DAY, NOW_S - 300));
      final List<String> values = Arrays.asList(
            valid.replaceFirst("^v1\\.0\\.", "v1.1."), // changed persistence flag
            valid.substring(0, valid.length() - 2) + (valid.endsWith("AA") ? "BB" : "AA"), // bad signature
            foreign, // signed by another key
            valid.substring(0, valid.length() / 2), // truncated
            "v1.garbage", "garbage", REFRESH, "x".repeat(8000));

      for (final String value : values) {
         final AuthFacade.Answer answer = facade.refresh(newShape(value), null);

         assertThat(answer.getStatus()).isEqualTo(401);
         assertThat(code(answer)).isEqualTo("session_invalid");
         assertThat(maxAge(answer.getSetCookie())).isZero();
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void inactiveBrowserSessionIsInvalidWhilePersistentOneOfTheSameAgeRefreshes() {
      // 30 minutes of inactivity plus the lifetime of the access token issued by the last refresh
      final long limit = 30 * 60 + EXPIRES_IN;

      final AuthFacade.Answer inactive = facade.refresh(newShape(cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - limit - 1))), null);
      assertThat(inactive.getStatus()).isEqualTo(401);
      assertThat(code(inactive)).isEqualTo("session_invalid");
      assertThat(maxAge(inactive.getSetCookie())).isZero();
      // no new token is asked for, the old one is given up
      assertThat(gateway.calls).containsExactly("revoke:" + REFRESH);

      gateway.calls.clear();
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      final AuthFacade.Answer persistent = facade.refresh(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - limit - 1))), null);
      assertThat(persistent.getStatus()).isEqualTo(200);
      assertThat(gateway.calls).containsExactly("refresh:" + REFRESH);

      gateway.calls.clear();
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      final AuthFacade.Answer active = facade.refresh(newShape(cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - limit))), null);
      assertThat(active.getStatus()).isEqualTo(200);
      assertThat(session(active).isPersistent()).isFalse();
   }

   @Test
   public void inactiveSessionIsInvalidEvenWhenItsTokenCannotBeRevoked() {
      gateway.answers.add(new Auth0Exception("Failed to execute request", new IOException("connection refused")));

      final AuthFacade.Answer answer = facade.refresh(newShape(cookies.encode(session(REFRESH, false, NOW_S - DAY, NOW_S - 3 * 60 * 60))), null);

      assertThat(answer.getStatus()).isEqualTo(401);
      assertThat(code(answer)).isEqualTo("session_invalid");
      assertThat(maxAge(answer.getSetCookie())).isZero();
   }

   @Test
   public void sessionPastAbsoluteLifetimeIsInvalid() {
      for (final boolean persistent : new boolean[] { true, false }) {
         final AuthFacade.Answer answer = facade.refresh(newShape(cookies.encode(session(REFRESH, persistent, NOW_S - 30 * DAY, NOW_S - 60))), null);

         assertThat(answer.getStatus()).isEqualTo(401);
         assertThat(code(answer)).isEqualTo("session_invalid");
         assertThat(maxAge(answer.getSetCookie())).isZero();
      }
      assertThat(gateway.calls).doesNotContain("refresh:" + REFRESH);
   }

   // ---- logout

   @Test
   public void logoutRevokesTokenClearsCookieAndInvalidatesSession() {
      final AuthFacade.Answer answer = facade.logout(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))));

      assertThat(answer.getStatus()).isEqualTo(204);
      assertThat(answer.getEntity()).isNull();
      assertThat(answer.getSetCookie()).startsWith(COOKIE_NAME + "=;");
      assertThat(maxAge(answer.getSetCookie())).isZero();
      assertThat(attributes(answer.getSetCookie())).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(answer.isInvalidateSession()).isTrue();
      assertThat(gateway.calls).containsExactly("revoke:" + REFRESH);
   }

   @Test
   public void logoutWithoutCookieSucceeds() {
      final AuthFacade.Answer answer = facade.logout(newShape(null));

      assertThat(answer.getStatus()).isEqualTo(204);
      assertThat(answer.isInvalidateSession()).isTrue();
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void logoutWithUnreadableCookieClearsItWithoutAuth0Call() {
      final AuthFacade.Answer answer = facade.logout(newShape("v1.garbage"));

      assertThat(answer.getStatus()).isEqualTo(204);
      assertThat(maxAge(answer.getSetCookie())).isZero();
      assertThat(answer.isInvalidateSession()).isTrue();
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void logoutEndsTheSessionInThisBrowserEvenWhenAuth0IsDown() {
      gateway.answers.add(new Auth0Exception("Failed to execute request", new SocketTimeoutException("timeout")));

      final AuthFacade.Answer answer = facade.logout(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))));

      assertThat(answer.getStatus()).isEqualTo(204);
      assertThat(maxAge(answer.getSetCookie())).isZero();
      assertThat(answer.isInvalidateSession()).isTrue();
      assertThat(events()).hasSize(1);
      assertThat(events().get(0)).contains("endpoint=logout").contains("outcome=ok_revoke_failed");
   }

   @Test
   public void logoutWithoutCustomHeaderLeavesCookieAndSessionUntouched() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      for (final AuthFacade.Call call : Arrays.asList(call(null, APP, "same-origin", cookie), call("", APP, null, cookie), call("1", OTHER, "same-site", cookie))) {
         final AuthFacade.Answer answer = facade.logout(call);

         assertThat(answer.getStatus()).isEqualTo(403);
         assertThat(answer.getSetCookie()).isNull();
         assertThat(answer.isInvalidateSession()).isFalse();
      }
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   // ---- legacy token revocation

   @Test
   public void revokeLegacyRevokesGivenTokenAndLeavesCookieAndSessionUntouched() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      final AuthFacade.Answer answer = facade.revokeLegacy(newShape(cookie), "{\"token\":\"" + LEGACY + "\"}");

      assertThat(answer.getStatus()).isEqualTo(204);
      assertThat(answer.getSetCookie()).isNull();
      assertThat(answer.isInvalidateSession()).isFalse();
      assertThat(gateway.calls).containsExactly("revoke:" + LEGACY);
      assertThat(cookieReads).isZero();
   }

   @Test
   public void revokeLegacyWithoutCustomHeaderOrFromUnlistedOriginIsRefused() {
      final String body = "{\"token\":\"" + LEGACY + "\"}";

      for (final AuthFacade.Call call : Arrays.asList(call(null, APP, "same-origin", null), call("1", OTHER, null, null), call("1", null, "same-site", null))) {
         final AuthFacade.Answer answer = facade.revokeLegacy(call, body);

         assertThat(answer.getStatus()).isEqualTo(403);
         assertThat(answer.getSetCookie()).isNull();
         assertThat(answer.isInvalidateSession()).isFalse();
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void revokeLegacyNeedsToken() {
      for (final String body : new String[] { null, "", "{}", "{\"token\":\"\"}", "{\"token\":7}", "nonsense" }) {
         final AuthFacade.Answer answer = facade.revokeLegacy(newShape(null), body);

         assertThat(answer.getStatus()).as(String.valueOf(body)).isEqualTo(400);
         assertThat(code(answer)).isEqualTo("invalid_request");
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void revokeLegacyReportsUnavailableAuth0() {
      gateway.answers.add(new APIException(Map.of("error", "server_error"), 503));

      final AuthFacade.Answer answer = facade.revokeLegacy(newShape(null), "{\"token\":\"" + LEGACY + "\"}");

      assertThat(answer.getStatus()).isEqualTo(503);
      assertThat(code(answer)).isEqualTo("upstream_unavailable");
      assertThat(answer.getSetCookie()).isNull();
      assertThat(answer.isInvalidateSession()).isFalse();
   }

   // ---- old shapes

   @Test
   public void oldShapeRefreshReturnsOldBodyWithRefreshTokenAndSetsNoCookie() throws Exception {
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));

      final AuthFacade.Answer answer = facade.refresh(oldShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))), LEGACY);

      assertThat(answer.getStatus()).isEqualTo(200);
      assertThat(answer.getEntity()).isInstanceOf(TokenResponse.class);
      final TokenResponse body = (TokenResponse) answer.getEntity();
      assertThat(body.getAccessToken()).isEqualTo(ACCESS_2);
      assertThat(body.getRefreshToken()).isEqualTo(REFRESH_2);
      assertThat(body.getTokenType()).isEqualTo("Bearer");
      assertThat(body.getExpiresIn()).isEqualTo(EXPIRES_IN);
      assertThat(new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(body)).fieldNames()).toIterable()
                                                                                                      .containsExactlyInAnyOrder("accessToken", "refreshToken", "tokenType", "expiresIn");
      assertThat(answer.getSetCookie()).isNull();
      assertThat(answer.isInvalidateSession()).isFalse();
      assertThat(gateway.calls).containsExactly("refresh:" + LEGACY);
      assertThat(cookieReads).isZero();
   }

   @Test
   public void oldShapeExchangeReturnsOldBodyWithRefreshTokenAndSetsNoCookie() {
      gateway.answers.add(tokens(ACCESS, REFRESH));

      // the old user interface posts an empty object
      final AuthFacade.Answer answer = facade.exchangeCode(oldShape(null), CODE, "{}");

      assertThat(answer.getStatus()).isEqualTo(200);
      final TokenResponse body = (TokenResponse) answer.getEntity();
      assertThat(body.getAccessToken()).isEqualTo(ACCESS);
      assertThat(body.getRefreshToken()).isEqualTo(REFRESH);
      assertThat(body.getExpiresIn()).isEqualTo(EXPIRES_IN);
      assertThat(answer.getSetCookie()).isNull();
      assertThat(gateway.calls).containsExactly("exchange:" + CODE + ":null");
      assertThat(cookieReads).isZero();
   }

   @Test
   public void oldShapeRefreshWithValidCookieAndEmptyTokenIsBadRequest() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      for (final String token : new String[] { "", null }) {
         final AuthFacade.Answer answer = facade.refresh(oldShape(cookie), token);

         assertThat(answer.getStatus()).isEqualTo(400);
         assertThat(answer.getEntity()).isNotInstanceOf(TokenResponse.class);
         assertThat(String.valueOf(answer.getEntity())).doesNotContain(REFRESH);
         assertThat(answer.getSetCookie()).isNull();
      }
      assertThat(gateway.calls).isEmpty();
      assertThat(cookieReads).isZero();
   }

   @Test
   public void oldShapeExchangeWithoutCodeIsBadRequest() {
      for (final String code : new String[] { "", null }) {
         final AuthFacade.Answer answer = facade.exchangeCode(oldShape(null), code, "{}");

         assertThat(answer.getStatus()).isEqualTo(400);
         assertThat(answer.getSetCookie()).isNull();
      }
      assertThat(gateway.calls).isEmpty();
   }

   @Test
   public void oldShapeFailuresAreBadRequestsWithoutAnyPartOfCodeOrToken() {
      gateway.answers.add(new APIException(Map.of("error", "invalid_grant", "error_description", "Invalid authorization code"), 403));
      final AuthFacade.Answer exchange = facade.exchangeCode(oldShape(null), CODE, null);
      assertThat(exchange.getStatus()).isEqualTo(400);
      assertThat(String.valueOf(exchange.getEntity())).doesNotContain(CODE.substring(CODE.length() - 3)).isEqualTo("Unable to exchange code.");

      gateway.answers.add(new Auth0Exception("Failed to execute request", new IOException("connection refused")));
      final AuthFacade.Answer refresh = facade.refresh(oldShape(null), LEGACY);
      assertThat(refresh.getStatus()).isEqualTo(400);
      assertThat(String.valueOf(refresh.getEntity())).doesNotContain(LEGACY.substring(LEGACY.length() - 3)).isEqualTo("Unable to refresh token.");

      // short values used to break the message
      gateway.answers.add(new APIException(Map.of("error", "invalid_grant"), 403));
      assertThat(facade.exchangeCode(oldShape(null), "ab", null).getStatus()).isEqualTo(400);
      gateway.answers.add(new APIException(Map.of("error", "invalid_grant"), 403));
      assertThat(facade.refresh(oldShape(null), "x").getStatus()).isEqualTo(400);

      assertThat(exchange.getSetCookie()).isNull();
      assertThat(refresh.getSetCookie()).isNull();
   }

   // ---- missing signing key

   @Test
   public void withoutSigningKeyCookieEndpointsAnswerUnavailableAndSetNoCookie() throws Exception {
      when(configuration.get("signing_secret")).thenReturn(null);
      startNode();
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      final List<AuthFacade.Answer> answers = Arrays.asList(
            facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\"}"),
            facade.refresh(newShape(cookie), null),
            facade.refresh(newShape(null), null),
            facade.sessionType(newShape(cookie), "{\"persistent\":true}"),
            facade.logout(newShape(cookie)));

      for (final AuthFacade.Answer answer : answers) {
         assertThat(answer.getStatus()).isEqualTo(503);
         assertThat(code(answer)).isEqualTo("not_configured");
         assertThat(answer.getSetCookie()).isNull();
         assertThat(answer.isInvalidateSession()).isFalse();
      }
      assertThat(gateway.calls).isEmpty();
      // said once, with the name of the key and nothing of its value
      assertThat(logLines.stream().filter(line -> line.contains("signing_secret") && !line.startsWith("Auth event")).collect(Collectors.toList())).hasSize(1);
   }

   @Test
   public void withoutSigningKeyRequestsWithoutCookieStillWork() throws Exception {
      when(configuration.get("signing_secret")).thenReturn("");
      startNode();
      gateway.answers.add(tokens(ACCESS, REFRESH));
      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));

      assertThat(facade.exchangeCode(oldShape(null), CODE, null).getStatus()).isEqualTo(200);
      assertThat(facade.refresh(oldShape(null), LEGACY).getStatus()).isEqualTo(200);
      assertThat(facade.revokeLegacy(newShape(null), "{\"token\":\"" + LEGACY + "\"}").getStatus()).isEqualTo(204);
      // the CSRF refusal does not depend on the key
      assertThat(facade.refresh(call("1", OTHER, null, null), null).getStatus()).isEqualTo(403);
   }

   // ---- events

   @Test
   public void eachCallWritesOneEventWithShapeOutcomeAndBuild() {
      final String cookie = cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300));

      gateway.answers.add(tokens(ACCESS, REFRESH));
      facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\",\"codeVerifier\":\"" + VERIFIER + "\"}");
      assertEvent("exchange-code", "new", "ok", 200);

      gateway.answers.add(tokens(ACCESS, REFRESH));
      facade.exchangeCode(oldShape(null), CODE, null);
      assertEvent("exchange-code", "old", "ok", 200);

      facade.exchangeCode(oldShape(null), null, null);
      assertEvent("exchange-code", "old", "bad_request", 400);

      gateway.answers.add(new APIException(Map.of("error", "invalid_grant"), 403));
      facade.exchangeCode(newShape(null), null, "{\"code\":\"" + CODE + "\"}");
      assertEvent("exchange-code", "new", "exchange_failed", 400);

      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      facade.refresh(newShape(cookie), null);
      assertEvent("refresh", "new", "ok", 200);

      facade.refresh(newShape(null), null);
      assertEvent("refresh", "new", "no_session", 401);

      facade.refresh(newShape("v1.garbage"), null);
      assertEvent("refresh", "new", "session_invalid", 401);

      gateway.answers.add(new APIException(Map.of("error", "server_error"), 500));
      facade.refresh(newShape(cookie), null);
      assertEvent("refresh", "new", "upstream_unavailable", 503);

      facade.refresh(call("1", OTHER, "cross-site", cookie), null);
      assertEvent("refresh", "new", "csrf_refused", 403);

      gateway.answers.add(tokens(ACCESS_2, REFRESH_2));
      facade.refresh(oldShape(cookie), LEGACY);
      assertEvent("refresh", "old", "ok", 200);

      gateway.answers.add(new APIException(Map.of("error", "invalid_grant"), 403));
      facade.refresh(oldShape(cookie), LEGACY);
      assertEvent("refresh", "old", "session_invalid", 400);

      facade.refresh(oldShape(cookie), "");
      assertEvent("refresh", "old", "bad_request", 400);

      facade.sessionType(newShape(cookie), "{\"persistent\":false}");
      assertEvent("session-type", "new", "ok", 200);

      facade.sessionType(oldShape(cookie), "{\"persistent\":false}");
      assertEvent("session-type", "old", "csrf_refused", 403);

      facade.logout(newShape(cookie));
      assertEvent("logout", "new", "ok", 204);

      facade.logout(oldShape(cookie));
      assertEvent("logout", "old", "csrf_refused", 403);

      facade.revokeLegacy(newShape(null), "{\"token\":\"" + LEGACY + "\"}");
      assertEvent("revoke-legacy", "new", "ok", 204);

      facade.revokeLegacy(oldShape(null), "{\"token\":\"" + LEGACY + "\"}");
      assertEvent("revoke-legacy", "old", "csrf_refused", 403);

      // nothing of any token, code, verifier or cookie in any line
      final String all = String.join("\n", logLines);
      for (final String secret : Arrays.asList(CODE, VERIFIER, ACCESS, ACCESS_2, REFRESH, REFRESH_2, LEGACY, cookie, KEY)) {
         assertThat(all).doesNotContain(secret).doesNotContain(secret.substring(secret.length() - 3)).doesNotContain(secret.substring(0, 6));
      }
   }

   @Test
   public void eventCarriesSanitizedBuildOfTheUserInterface() {
      facade.refresh(new AuthFacade.Call("1", APP, null, "2026.12.1-rc_1", this::readCookie), null);
      assertThat(events().get(0)).contains("build=2026.12.1-rc_1");

      logLines.clear();
      facade.refresh(new AuthFacade.Call("1", APP, null, null, this::readCookie), null);
      assertThat(events().get(0)).contains("build=-");

      logLines.clear();
      facade.refresh(new AuthFacade.Call("1", APP, null, "1\n" + "Auth event [forged] " + "x".repeat(200), this::readCookie), null);
      assertThat(events()).hasSize(1);
      assertThat(logLines).allSatisfy(line -> assertThat(line).doesNotContain("\n").doesNotContain("forged]").hasSizeLessThan(200));
   }

   @Test
   public void failuresAreLoggedWithoutMessagesOfTheirCauses() {
      // whatever an exception says, it does not get into the log
      gateway.answers.add(new Auth0Exception("Request with token " + REFRESH + " failed", new IOException(REFRESH)));

      facade.refresh(newShape(cookies.encode(session(REFRESH, true, NOW_S - DAY, NOW_S - 300))), null);

      assertThat(String.join("\n", logLines)).doesNotContain(REFRESH);
   }

   // ---- helpers

   private String cookieValue;

   private String readCookie(final String name) {
      cookieReads++;
      return COOKIE_NAME.equals(name) ? cookieValue : null;
   }

   private AuthFacade.Call call(final String header, final String origin, final String secFetchSite, final String cookie) {
      // one cookie jar per call
      return new AuthFacade.Call(header, origin, secFetchSite, "77", name -> {
         cookieReads++;
         return COOKIE_NAME.equals(name) ? cookie : null;
      });
   }

   private AuthFacade.Call newShape(final String cookie) {
      return call("1", APP, "same-site", cookie);
   }

   private AuthFacade.Call oldShape(final String cookie) {
      return call(null, APP, "same-site", cookie);
   }

   private void assertEvent(final String endpoint, final String shape, final String outcome, final int status) {
      final List<String> events = events();
      assertThat(events).as(endpoint + " " + shape + " " + outcome).hasSize(1);
      assertThat(events.get(0)).contains("endpoint=" + endpoint + ",").contains("shape=" + shape + ",").contains("outcome=" + outcome + ",").contains("status=" + status + ",").contains("build=77");
      logLines.removeIf(line -> line.startsWith("Auth event"));
   }

   private List<String> events() {
      return logLines.stream().filter(line -> line.startsWith("Auth event")).collect(Collectors.toList());
   }

   private static RefreshCookie.Session session(final String token, final boolean persistent, final long issuedAt, final long lastRefresh) {
      return new RefreshCookie.Session(token, persistent, issuedAt, lastRefresh, EXPIRES_IN);
   }

   private static String value(final AuthFacade.Answer answer) {
      final String header = answer.getSetCookie();
      return header.substring(header.indexOf('=') + 1, header.indexOf(';'));
   }

   private RefreshCookie.Session session(final AuthFacade.Answer answer) {
      final RefreshCookie.Session session = cookies.decode(value(answer));
      assertThat(session).isNotNull();
      return session;
   }

   private static String code(final AuthFacade.Answer answer) {
      assertThat(answer.getEntity()).isInstanceOf(Map.class);
      return String.valueOf(((Map<?, ?>) answer.getEntity()).get("code"));
   }

   private static List<String> attributes(final String header) {
      return Arrays.stream(header.split(";")).skip(1).map(String::trim).collect(Collectors.toList());
   }

   private static long maxAge(final String header) {
      assertThat(header).isNotNull();
      return attributes(header).stream().filter(a -> a.startsWith("Max-Age=")).map(a -> Long.parseLong(a.substring(8))).findFirst().orElseThrow();
   }

   private static Auth0TokenGateway.Tokens tokens(final String accessToken, final String refreshToken) {
      return new Auth0TokenGateway.Tokens(accessToken, refreshToken, "Bearer", EXPIRES_IN);
   }

   private static void set(final Object target, final String name, final Object value) throws Exception {
      final Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
   }

   /**
    * Answers the calls with the prepared tokens or failures, in their order. A revocation succeeds unless a failure is prepared.
    */
   private static class FakeGateway implements Auth0TokenGateway {

      final List<String> calls = new ArrayList<>();
      final Deque<Object> answers = new ArrayDeque<>();

      @Override
      public Tokens exchangeCode(final String code, final String codeVerifier) throws Auth0Exception {
         calls.add("exchange:" + code + ":" + codeVerifier);
         return next();
      }

      @Override
      public Tokens refreshToken(final String refreshToken) throws Auth0Exception {
         calls.add("refresh:" + refreshToken);
         return next();
      }

      @Override
      public void revokeToken(final String refreshToken) throws Auth0Exception {
         calls.add("revoke:" + refreshToken);
         if (!answers.isEmpty() && answers.peek() instanceof Exception) {
            next();
         }
      }

      private Tokens next() throws Auth0Exception {
         final Object answer = answers.poll();
         if (answer instanceof Auth0Exception) {
            throw (Auth0Exception) answer;
         }
         if (answer instanceof RuntimeException) {
            throw (RuntimeException) answer;
         }
         if (answer == null) {
            throw new IllegalStateException("No answer prepared");
         }
         return (Tokens) answer;
      }
   }
}
