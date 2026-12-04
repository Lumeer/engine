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
package io.lumeer.remote.rest;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.core.auth.FakeAuth0TokenGateway;
import io.lumeer.core.auth.RefreshCookie;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import com.auth0.exception.APIException;
import com.auth0.exception.Auth0Exception;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The HTTP contract of the auth endpoints: the cookie-based requests of the new shape (marked by the custom header)
 * and the requests of the old shape, which keep working as before. Auth0 is replaced by {@link FakeAuth0TokenGateway}
 * for the whole deployed archive, nothing here reaches Auth0.
 */
@ExtendWith(ArquillianExtension.class)
public class AuthServiceIT extends ServiceIntegrationTestBase {

   private static final String AUTH_HEADER = "X-Lumeer-Auth";
   private static final String OTHER_ORIGIN = "https://other.example.com";
   private static final String SESSION_COOKIE = "JSESSIONID";

   private static final String CODE = "authCODE-4f9a_Xyz123";
   private static final String VERIFIER = "pkceVERIFIER-0a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r";
   private static final String ACCESS = "eyACCESS.token-one.sig";
   private static final String ACCESS_2 = "eyACCESS.token-two.sig";
   private static final String REFRESH = "rtREFRESH-token-one-93jd";
   private static final String REFRESH_2 = "rtREFRESH-token-two-55kq";
   private static final String LEGACY = "rtLEGACY-token-zero-17ab";
   private static final long EXPIRES_IN = 600;

   private final ObjectMapper mapper = new ObjectMapper();

   @Inject
   private FakeAuth0TokenGateway auth0;

   @Inject
   private DefaultConfigurationProducer configurationProducer;

   private RefreshCookie cookies;
   private String cookieName;
   private String origin;

   @BeforeEach
   public void prepare() {
      auth0.reset();
      cookies = RefreshCookie.fromConfiguration(configurationProducer);
      cookieName = cookies.getName();
      // the first origin of the allow-list of the property file the engine runs with
      origin = Arrays.stream(String.valueOf(configurationProducer.get("cors_allowed_origins")).split(",")).map(String::trim).filter(s -> !s.isEmpty()).findFirst().orElseThrow();
      assertThat(cookies.isConfigured()).as("signing_secret must be set in the property file of the tests").isTrue();
   }

   // ---- new shape

   @Test
   public void exchangeSetsHttpOnlySessionCookieAndReturnsNoRefreshToken() throws Exception {
      auth0.willAnswer(ACCESS, REFRESH, EXPIRES_IN);

      final Response response = newShape("exchange-code").post(Entity.json("{\"code\":\"" + CODE + "\",\"codeVerifier\":\"" + VERIFIER + "\"}"));
      final String body = response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(200);
      final JsonNode json = mapper.readTree(body);
      assertThat(json.get("accessToken").asText()).isEqualTo(ACCESS);
      assertThat(json.get("expiresIn").asLong()).isEqualTo(EXPIRES_IN);
      assertThat(json.get("persistent").asBoolean()).isFalse();
      assertThat(json.fieldNames()).toIterable().containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn", "persistent");
      assertThat(body).doesNotContain(REFRESH).doesNotContainIgnoringCase("refresh");
      assertThat(response.getHeaderString("Cache-Control")).contains("no-store");

      final String setCookie = refreshCookieHeader(response);
      assertThat(setCookie).isNotNull();
      assertThat(attributes(setCookie)).contains("HttpOnly", "SameSite=Strict", "Path=/");
      assertThat(attributes(setCookie).contains("Secure")).isEqualTo(cookies.isSecure());
      assertThat(setCookie.toLowerCase()).doesNotContain("domain").doesNotContain("max-age").doesNotContain("expires");
      final RefreshCookie.Session session = cookies.decode(value(setCookie));
      assertThat(session).isNotNull();
      assertThat(session.getRefreshToken()).isEqualTo(REFRESH);
      assertThat(session.isPersistent()).isFalse();
      assertThat(auth0.getCalls()).containsExactly("exchange:" + CODE + ":" + VERIFIER);
   }

   @Test
   public void exchangeFromUnlistedOriginIsRefused() {
      final Response response = request("exchange-code").header(AUTH_HEADER, "1").header("Origin", OTHER_ORIGIN).post(Entity.json("{\"code\":\"" + CODE + "\"}"));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void refreshIssuesNewAccessTokenAndCookieWithRotatedToken() throws Exception {
      final String cookie = login();
      auth0.willAnswer(ACCESS_2, REFRESH_2, EXPIRES_IN);

      final Response response = newShape("refresh").header("Cookie", cookieName + "=" + cookie).post(Entity.json(""));
      final String body = response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(200);
      final JsonNode json = mapper.readTree(body);
      assertThat(json.get("accessToken").asText()).isEqualTo(ACCESS_2);
      assertThat(json.get("persistent").asBoolean()).isFalse();
      assertThat(body).doesNotContain(REFRESH_2).doesNotContain(REFRESH).doesNotContainIgnoringCase("refresh");
      final RefreshCookie.Session session = cookies.decode(value(refreshCookieHeader(response)));
      assertThat(session.getRefreshToken()).isEqualTo(REFRESH_2);
      assertThat(session.isPersistent()).isFalse();
      assertThat(refreshCookieHeader(response).toLowerCase()).doesNotContain("max-age");
      assertThat(auth0.getCalls()).containsExactly("refresh:" + REFRESH);
   }

   @Test
   public void refreshWithoutCookieIsNoSession() throws Exception {
      final Response response = newShape("refresh").post(Entity.json(""));

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(mapper.readTree(response.readEntity(String.class)).get("code").asText()).isEqualTo("no_session");
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void refreshRefusedByAuth0IsSessionInvalidAndClearsCookie() throws Exception {
      final String cookie = login();
      auth0.willFail(new APIException(Map.of("error", "invalid_grant", "error_description", "Unknown or invalid refresh token."), 403));

      final Response response = newShape("refresh").header("Cookie", cookieName + "=" + cookie).post(Entity.json(""));

      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(mapper.readTree(response.readEntity(String.class)).get("code").asText()).isEqualTo("session_invalid");
      assertThat(refreshCookieHeader(response)).startsWith(cookieName + "=;");
      assertThat(attributes(refreshCookieHeader(response))).contains("Max-Age=0", "HttpOnly", "SameSite=Strict", "Path=/");
   }

   @Test
   public void refreshWhileAuth0IsDownIsUnavailableAndLeavesCookieUntouched() throws Exception {
      final String cookie = login();

      auth0.willFail(new Auth0Exception("Failed to execute request", new IOException("timeout")));
      final Response timeout = newShape("refresh").header("Cookie", cookieName + "=" + cookie).post(Entity.json(""));
      assertThat(timeout.getStatus()).isEqualTo(503);
      assertThat(mapper.readTree(timeout.readEntity(String.class)).get("code").asText()).isEqualTo("upstream_unavailable");
      assertThat(refreshCookieHeader(timeout)).isNull();

      auth0.willFail(new APIException(Map.of("error", "too_many_requests"), 429));
      final Response rateLimit = newShape("refresh").header("Cookie", cookieName + "=" + cookie).post(Entity.json(""));
      assertThat(rateLimit.getStatus()).isEqualTo(503);
      rateLimit.readEntity(String.class);
      assertThat(refreshCookieHeader(rateLimit)).isNull();
   }

   @Test
   public void refreshWithTamperedOrMalformedCookieIsSessionInvalid() throws Exception {
      final String cookie = login();

      for (final String value : new String[] { cookie.replaceFirst("^v1\\.0\\.", "v1.1."), cookie.substring(0, cookie.length() / 2), "garbage" }) {
         final Response response = newShape("refresh").header("Cookie", cookieName + "=" + value).post(Entity.json(""));

         assertThat(response.getStatus()).isEqualTo(401);
         assertThat(mapper.readTree(response.readEntity(String.class)).get("code").asText()).isEqualTo("session_invalid");
         assertThat(attributes(refreshCookieHeader(response))).contains("Max-Age=0");
      }
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void cookieDrivenRefreshFromUnlistedOriginIsRefused() {
      final String cookie = login();

      final Response response = request("refresh").header(AUTH_HEADER, "1").header("Origin", OTHER_ORIGIN).header("Sec-Fetch-Site", "same-site")
                                                  .header("Cookie", cookieName + "=" + cookie).post(Entity.json(""));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void sessionTypeReissuesCookieAsPersistentAndBack() throws Exception {
      final String cookie = login();

      final Response persistent = newShape("session-type").header("Cookie", cookieName + "=" + cookie).post(Entity.json("{\"persistent\":true}"));
      assertThat(persistent.getStatus()).isEqualTo(200);
      assertThat(mapper.readTree(persistent.readEntity(String.class)).get("persistent").asBoolean()).isTrue();
      final String persistentHeader = refreshCookieHeader(persistent);
      final long maxAge = attributes(persistentHeader).stream().filter(a -> a.startsWith("Max-Age=")).map(a -> Long.parseLong(a.substring(8))).findFirst().orElseThrow();
      assertThat(maxAge).isPositive().isLessThanOrEqualTo(cookies.getAbsoluteLifetime().getSeconds());
      assertThat(attributes(persistentHeader)).contains("HttpOnly", "SameSite=Strict", "Path=/");
      assertThat(cookies.decode(value(persistentHeader)).isPersistent()).isTrue();
      assertThat(cookies.decode(value(persistentHeader)).getRefreshToken()).isEqualTo(REFRESH);

      final Response back = newShape("session-type").header("Cookie", cookieName + "=" + value(persistentHeader)).post(Entity.json("{\"persistent\":false}"));
      assertThat(back.getStatus()).isEqualTo(200);
      back.readEntity(String.class);
      assertThat(refreshCookieHeader(back).toLowerCase()).doesNotContain("max-age");
      assertThat(cookies.decode(value(refreshCookieHeader(back))).isPersistent()).isFalse();
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void logoutRevokesTokenClearsCookieAndInvalidatesSession() {
      final String cookie = login();
      final String httpSession = httpSession();
      assertThat(startsNewHttpSession(httpSession)).isFalse();

      final Response response = newShape("logout").header("Cookie", cookieName + "=" + cookie + "; " + SESSION_COOKIE + "=" + httpSession).post(Entity.json(""));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(204);
      assertThat(refreshCookieHeader(response)).startsWith(cookieName + "=;");
      assertThat(attributes(refreshCookieHeader(response))).contains("Max-Age=0", "HttpOnly", "SameSite=Strict", "Path=/");
      assertThat(auth0.getCalls()).containsExactly("revoke:" + REFRESH);
      assertThat(startsNewHttpSession(httpSession)).isTrue();
   }

   @Test
   public void logoutWithoutCookieSucceeds() {
      final Response response = newShape("logout").post(Entity.json(""));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(204);
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void logoutWithoutCustomHeaderLeavesCookieAndSessionUntouched() {
      final String cookie = login();
      final String httpSession = httpSession();

      final Response response = request("logout").header("Origin", origin).header("Cookie", cookieName + "=" + cookie + "; " + SESSION_COOKIE + "=" + httpSession).post(Entity.json(""));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).isEmpty();
      assertThat(startsNewHttpSession(httpSession)).isFalse();
   }

   @Test
   public void revokeLegacyRevokesGivenTokenAndLeavesCookieAndSessionUntouched() {
      final String cookie = login();
      final String httpSession = httpSession();

      final Response response = newShape("revoke-legacy").header("Cookie", cookieName + "=" + cookie + "; " + SESSION_COOKIE + "=" + httpSession).post(Entity.json("{\"token\":\"" + LEGACY + "\"}"));
      response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(204);
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).containsExactly("revoke:" + LEGACY);
      assertThat(startsNewHttpSession(httpSession)).isFalse();

      final Response refused = request("revoke-legacy").header("Origin", origin).post(Entity.json("{\"token\":\"" + LEGACY + "\"}"));
      refused.readEntity(String.class);
      assertThat(refused.getStatus()).isEqualTo(403);
      assertThat(auth0.getCalls()).hasSize(1);
   }

   @Test
   public void preflightOfAllowListedOriginAllowsCustomHeaderAndCredentials() {
      final Response response = request("refresh").header("Origin", origin).header("Access-Control-Request-Method", "POST")
                                                  .header("Access-Control-Request-Headers", "x-lumeer-auth").options();
      response.readEntity(String.class);

      assertThat(response.getHeaderString("Access-Control-Allow-Origin")).isEqualTo(origin);
      assertThat(response.getHeaderString("Access-Control-Allow-Credentials")).isEqualTo("true");
      assertThat(response.getHeaderString("Access-Control-Allow-Headers")).containsIgnoringCase("x-lumeer-auth");
   }

   // ---- requests of the user interface released before the cookie

   @Test
   public void refreshWithTokenInQueryStringIsRefusedWithoutAuth0Call() {
      final String cookie = login();

      final List<Response> responses = new ArrayList<>();
      // exactly what the user interface released before sent
      responses.add(client.target(basePath() + "auth/refresh").queryParam("token", LEGACY).request(MediaType.APPLICATION_JSON).post(Entity.json("{}")));
      responses.add(client.target(basePath() + "auth/refresh").queryParam("token", LEGACY).request(MediaType.APPLICATION_JSON).header("Origin", origin).header("Cookie", cookieName + "=" + cookie).post(Entity.json("{}")));

      for (final Response response : responses) {
         final String body = response.readEntity(String.class);

         assertThat(response.getStatus()).isEqualTo(403);
         assertThat(body).doesNotContain(REFRESH).doesNotContain(LEGACY).doesNotContain("refreshToken");
         assertThat(refreshCookieHeader(response)).isNull();
      }
      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void exchangeWithCodeInQueryStringIsRefusedWithoutAuth0Call() {
      final List<Response> responses = new ArrayList<>();
      responses.add(client.target(basePath() + "auth/exchange-code").queryParam("code", CODE).request(MediaType.APPLICATION_JSON).post(Entity.json("{}")));
      responses.add(request("exchange-code").header("Origin", origin).post(Entity.json("{\"code\":\"" + CODE + "\"}")));

      for (final Response response : responses) {
         final String body = response.readEntity(String.class);

         assertThat(response.getStatus()).isEqualTo(403);
         assertThat(body).doesNotContain("accessToken").doesNotContain("refreshToken");
         assertThat(refreshCookieHeader(response)).isNull();
      }

      // without a body the request does not get to the endpoint at all
      final Response noBody = client.target(basePath() + "auth/exchange-code").queryParam("code", CODE).request(MediaType.APPLICATION_JSON).post(null);
      assertThat(noBody.readEntity(String.class)).doesNotContain("accessToken").doesNotContain("refreshToken");
      assertThat(noBody.getStatus()).isEqualTo(415);
      assertThat(refreshCookieHeader(noBody)).isNull();

      assertThat(auth0.getCalls()).isEmpty();
   }

   @Test
   public void tokenInQueryStringIsIgnoredAndNoAnswerContainsRefreshToken() throws Exception {
      final String cookie = login();
      auth0.willAnswer(ACCESS_2, REFRESH_2, EXPIRES_IN);

      // the cookie decides, whatever the query string says
      final Response response = client.target(basePath() + "auth/refresh").queryParam("token", LEGACY).request(MediaType.APPLICATION_JSON)
                                      .header(AUTH_HEADER, "1").header("Origin", origin).header("Cookie", cookieName + "=" + cookie).post(Entity.json("{}"));
      final String body = response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(mapper.readTree(body).fieldNames()).toIterable().containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn", "persistent");
      assertThat(body).doesNotContain(REFRESH).doesNotContain(REFRESH_2).doesNotContain(LEGACY).doesNotContainIgnoringCase("refresh");
      assertThat(auth0.getCalls()).containsExactly("refresh:" + REFRESH);
   }

   // ---- login with user name and password

   @Test
   public void userLoginSetsNoCookieAndIsLimitedPerClient() throws Exception {
      // without credentials the login fails before it gets to Auth0, the answer is the empty token holder as before
      final Response response = client.target(basePath() + "users/login").request(MediaType.APPLICATION_JSON)
                                      .post(Entity.form(new Form().param("userName", "").param("password", "")));
      final String body = response.readEntity(String.class);

      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(mapper.readTree(body).isObject()).isTrue();
      assertThat(refreshCookieHeader(response)).isNull();
      assertThat(auth0.getCalls()).isEmpty();

      // the only test that logs in this way: the attempts of one client address are limited
      Response last = response;
      for (int i = 0; i < 10; i++) {
         last = client.target(basePath() + "users/login").request(MediaType.APPLICATION_JSON)
                      .post(Entity.form(new Form().param("userName", "").param("password", "")));
         last.readEntity(String.class);
      }
      assertThat(last.getStatus()).isEqualTo(429);
      assertThat(Integer.parseInt(last.getHeaderString("Retry-After"))).isBetween(1, 60);
   }

   // ---- helpers

   private Invocation.Builder request(final String endpoint) {
      return client.target(basePath() + "auth/" + endpoint).request(MediaType.APPLICATION_JSON);
   }

   /**
    * A request as the cookie-based user interface running on an allow-listed origin sends it.
    */
   private Invocation.Builder newShape(final String endpoint) {
      return request(endpoint).header(AUTH_HEADER, "1").header("Origin", origin).header("Sec-Fetch-Site", "same-site");
   }

   /**
    * @return the value of the refresh cookie of a fresh browser session.
    */
   private String login() {
      auth0.willAnswer(ACCESS, REFRESH, EXPIRES_IN);
      final Response response = newShape("exchange-code").post(Entity.json("{\"code\":\"" + CODE + "\"}"));
      response.readEntity(String.class);
      assertThat(response.getStatus()).isEqualTo(200);
      auth0.reset();
      return value(refreshCookieHeader(response));
   }

   /**
    * @return the id of a new HTTP session of the engine.
    */
   private String httpSession() {
      final Response response = newShape("refresh").post(Entity.json(""));
      response.readEntity(String.class);
      final String header = cookieHeader(response, SESSION_COOKIE);
      assertThat(header).as("the engine starts an HTTP session").isNotNull();
      return value(header);
   }

   /**
    * @return whether the engine does not know the HTTP session anymore and starts another one.
    */
   private boolean startsNewHttpSession(final String httpSession) {
      final Response response = newShape("refresh").header("Cookie", SESSION_COOKIE + "=" + httpSession).post(Entity.json(""));
      response.readEntity(String.class);
      final String header = cookieHeader(response, SESSION_COOKIE);
      return header != null && !value(header).isEmpty() && !value(header).equals(httpSession);
   }

   private String refreshCookieHeader(final Response response) {
      return cookieHeader(response, cookieName);
   }

   private static String cookieHeader(final Response response, final String name) {
      final List<String> headers = response.getStringHeaders().get("Set-Cookie");
      if (headers == null) {
         return null;
      }
      return headers.stream().filter(header -> header.startsWith(name + "=")).findFirst().orElse(null);
   }

   private static String value(final String setCookie) {
      final int end = setCookie.indexOf(';');
      return setCookie.substring(setCookie.indexOf('=') + 1, end < 0 ? setCookie.length() : end);
   }

   private static List<String> attributes(final String setCookie) {
      return Arrays.stream(setCookie.split(";")).skip(1).map(String::trim).collect(Collectors.toList());
   }
}
