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

import io.lumeer.api.model.SessionTokenResponse;
import io.lumeer.api.model.TokenResponse;
import io.lumeer.core.auth.Auth0TokenGateway;
import io.lumeer.core.auth.AuthCsrfCheck;
import io.lumeer.core.auth.AuthSettings;
import io.lumeer.core.auth.RefreshCookie;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import com.auth0.exception.APIException;
import com.auth0.exception.Auth0Exception;
import com.auth0.exception.RateLimitException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

import org.apache.commons.lang3.StringUtils;

/**
 * The login session of a browser: the Auth0 refresh token is kept in an HttpOnly cookie ({@link RefreshCookie})
 * and the page gets access tokens only.
 * <p>
 * A request carrying the custom header ({@link AuthCsrfCheck#HEADER}) is of the new shape: it passes the CSRF check,
 * works with the cookie and never gets a refresh token in the answer. A request without the header is of the old
 * shape used by the user interface released before: tokens in the query string and in the answer, the cookie is
 * neither read nor set.
 * <p>
 * Every call writes one event to the log: endpoint, shape, outcome and the build of the user interface,
 * never any part of a token, code or cookie.
 */
@RequestScoped
public class AuthFacade extends AbstractFacade {

   public static final String EXCHANGE_CODE = "exchange-code";
   public static final String REFRESH = "refresh";
   public static final String SESSION_TYPE = "session-type";
   public static final String LOGOUT = "logout";
   public static final String REVOKE_LEGACY = "revoke-legacy";

   /** no cookie came with the request */
   public static final String NO_SESSION = "no_session";
   /** the session ended: revoked, expired, its lifetime or inactivity limit reached, or the cookie is not ours */
   public static final String SESSION_INVALID = "session_invalid";
   /** Auth0 failed or cannot be reached, nothing is known about the session */
   public static final String UPSTREAM_UNAVAILABLE = "upstream_unavailable";
   public static final String CSRF_REFUSED = "csrf_refused";
   public static final String INVALID_REQUEST = "invalid_request";
   public static final String EXCHANGE_FAILED = "exchange_failed";
   public static final String NOT_CONFIGURED = "not_configured";
   public static final String NO_REFRESH_TOKEN = "no_refresh_token";

   private static final String OK = "ok";
   private static final String OK_REVOKE_FAILED = "ok_revoke_failed";
   private static final String BAD_REQUEST = "bad_request";

   private static final int MAX_BODY_LENGTH = 16 * 1024;
   private static final int MAX_BUILD_LENGTH = 32;

   private static final Logger log = Logger.getLogger(AuthFacade.class.getName());
   private static final ObjectMapper mapper = new ObjectMapper();
   private static final Pattern NOT_BUILD_CHARACTER = Pattern.compile("[^A-Za-z0-9._-]");

   // Auth0 errors of a refusal that say the client is misconfigured, not that the user's token is bad
   private static final Set<String> CLIENT_ERRORS = Set.of("invalid_client", "unauthorized_client", "invalid_request", "too_many_requests");

   /**
    * What the facade needs to know about the HTTP request.
    */
   public static final class Call {

      private final String authHeader;
      private final String origin;
      private final String secFetchSite;
      private final String uiBuild;
      private final Function<String, String> cookies;

      /**
       * @param authHeader
       *       the value of the {@link AuthCsrfCheck#HEADER} request header.
       * @param origin
       *       the value of the Origin request header.
       * @param secFetchSite
       *       the value of the Sec-Fetch-Site request header.
       * @param uiBuild
       *       the build of the user interface that sent the request, if it said so.
       * @param cookies
       *       gives the value of the request cookie of the given name, null when there is none. Asked only by requests
       *       that passed the CSRF check.
       */
      public Call(final String authHeader, final String origin, final String secFetchSite, final String uiBuild, final Function<String, String> cookies) {
         this.authHeader = authHeader;
         this.origin = origin;
         this.secFetchSite = secFetchSite;
         this.uiBuild = uiBuild;
         this.cookies = cookies;
      }
   }

   /**
    * The HTTP answer to give.
    */
   public static final class Answer {

      private final int status;
      private final Object entity;
      private final String setCookie;
      private final boolean invalidateSession;

      private Answer(final int status, final Object entity, final String setCookie, final boolean invalidateSession) {
         this.status = status;
         this.entity = entity;
         this.setCookie = setCookie;
         this.invalidateSession = invalidateSession;
      }

      public int getStatus() {
         return status;
      }

      /**
       * @return the body: an object to be sent as JSON, a plain text (old shape errors), or null for no body.
       */
      public Object getEntity() {
         return entity;
      }

      /**
       * @return the value of the Set-Cookie header to add, null to leave the cookie of the browser untouched.
       */
      public String getSetCookie() {
         return setCookie;
      }

      /**
       * @return whether the HTTP session of the request is to be invalidated.
       */
      public boolean isInvalidateSession() {
         return invalidateSession;
      }
   }

   /**
    * Either the valid session of the request, or the answer saying why there is none.
    */
   private static final class SessionCheck {

      private final RefreshCookie.Session session;
      private final Answer answer;

      private SessionCheck(final RefreshCookie.Session session, final Answer answer) {
         this.session = session;
         this.answer = answer;
      }
   }

   private enum Failure {
      /** Auth0 refused the code or token for good */
      REFUSED,
      /** anything else: nothing is known about the code or token */
      UNAVAILABLE
   }

   @Inject
   private Auth0TokenGateway tokenGateway;

   // the CORS policy and the cookie, the same for all requests of the node
   @Inject
   private AuthSettings authSettings;

   private Clock clock = Clock.systemUTC();

   /**
    * Exchanges the authorization code of a finished login.
    * New shape: the code and the optional PKCE verifier come in the JSON body ({@code {"code": "...", "codeVerifier": "..."}}),
    * the session starts as a browser session. Old shape: the code comes in the query string.
    *
    * @param queryCode
    *       the value of the code query parameter.
    * @param body
    *       the body of the request.
    */
   public Answer exchangeCode(final Call call, final String queryCode, final String body) {
      if (!AuthCsrfCheck.isNewShape(call.authHeader)) {
         return oldShapeExchange(call, queryCode);
      }

      final RefreshCookie cookie = authSettings.getRefreshCookie();
      final Answer refusal = refuse(call, EXCHANGE_CODE, cookie, true);
      if (refusal != null) {
         return refusal;
      }

      final JsonNode json = parse(body);
      final String code = text(json, "code");
      if (code == null) {
         return answer(call, EXCHANGE_CODE, BAD_REQUEST, 400, error(INVALID_REQUEST));
      }

      final Auth0TokenGateway.Tokens tokens;
      try {
         tokens = tokenGateway.exchangeCode(code, text(json, "codeVerifier"));
      } catch (Auth0Exception | RuntimeException e) {
         // the cookie of a previous session, if any, stays as it is
         return isRefused(e)
               ? answer(call, EXCHANGE_CODE, EXCHANGE_FAILED, 400, error(EXCHANGE_FAILED))
               : answer(call, EXCHANGE_CODE, UPSTREAM_UNAVAILABLE, 503, error(UPSTREAM_UNAVAILABLE));
      }

      if (StringUtils.isEmpty(tokens.getRefreshToken()) || StringUtils.isEmpty(tokens.getAccessToken())) {
         return answer(call, EXCHANGE_CODE, NO_REFRESH_TOKEN, 500, error(NO_REFRESH_TOKEN));
      }

      final Instant now = clock.instant();
      final RefreshCookie.Session session = new RefreshCookie.Session(tokens.getRefreshToken(), false, now.getEpochSecond(), now.getEpochSecond(), tokens.getExpiresIn());

      // the session this browser had before is given up, only now that the new one exists
      final RefreshCookie.Session previous = cookie.decode(call.cookies.apply(cookie.getName()));
      boolean revoked = true;
      if (previous != null && !previous.getRefreshToken().equals(tokens.getRefreshToken())) {
         revoked = revoke(previous.getRefreshToken());
      }

      return answer(call, EXCHANGE_CODE, revoked ? OK : OK_REVOKE_FAILED, 200,
            new SessionTokenResponse(tokens.getAccessToken(), tokens.getTokenType(), tokens.getExpiresIn(), false),
            cookie.setCookieHeader(session, now), false);
   }

   private Answer oldShapeExchange(final Call call, final String code) {
      if (StringUtils.isEmpty(code)) {
         return answer(call, EXCHANGE_CODE, BAD_REQUEST, 400, "Missing code.");
      }

      try {
         final Auth0TokenGateway.Tokens tokens = tokenGateway.exchangeCode(code, null);
         return answer(call, EXCHANGE_CODE, OK, 200, new TokenResponse(tokens.getAccessToken(), tokens.getRefreshToken(), tokens.getTokenType(), tokens.getExpiresIn()));
      } catch (Auth0Exception | RuntimeException e) {
         return answer(call, EXCHANGE_CODE, isRefused(e) ? EXCHANGE_FAILED : UPSTREAM_UNAVAILABLE, 400, "Unable to exchange code.");
      }
   }

   /**
    * Issues a new access token.
    * New shape: the refresh token is taken from the cookie, which is issued again. Old shape: the refresh token
    * comes in the query string and the new one is returned in the body.
    *
    * @param queryToken
    *       the value of the token query parameter.
    */
   public Answer refresh(final Call call, final String queryToken) {
      if (!AuthCsrfCheck.isNewShape(call.authHeader)) {
         return oldShapeRefresh(call, queryToken);
      }

      final RefreshCookie cookie = authSettings.getRefreshCookie();
      final Answer refusal = refuse(call, REFRESH, cookie, true);
      if (refusal != null) {
         return refusal;
      }

      final Instant now = clock.instant();
      final SessionCheck check = validSession(call, REFRESH, cookie, now, true); // the timeout ends the session for good
      if (check.answer != null) {
         return check.answer;
      }
      final RefreshCookie.Session session = check.session;

      final Auth0TokenGateway.Tokens tokens;
      try {
         tokens = tokenGateway.refreshToken(session.getRefreshToken());
      } catch (Auth0Exception | RuntimeException e) {
         return isRefused(e)
               ? answer(call, REFRESH, SESSION_INVALID, 401, error(SESSION_INVALID), cookie.clearCookieHeader(), false)
               : answer(call, REFRESH, UPSTREAM_UNAVAILABLE, 503, error(UPSTREAM_UNAVAILABLE));
      }

      if (StringUtils.isEmpty(tokens.getAccessToken())) {
         return answer(call, REFRESH, UPSTREAM_UNAVAILABLE, 503, error(UPSTREAM_UNAVAILABLE));
      }

      // Auth0 sends a new refresh token only when it rotates them
      final String refreshToken = StringUtils.isEmpty(tokens.getRefreshToken()) ? session.getRefreshToken() : tokens.getRefreshToken();
      final RefreshCookie.Session refreshed = new RefreshCookie.Session(refreshToken, session.isPersistent(), session.getIssuedAt(), now.getEpochSecond(), tokens.getExpiresIn());

      return answer(call, REFRESH, OK, 200,
            new SessionTokenResponse(tokens.getAccessToken(), tokens.getTokenType(), tokens.getExpiresIn(), session.isPersistent()),
            cookie.setCookieHeader(refreshed, now), false);
   }

   private Answer oldShapeRefresh(final Call call, final String token) {
      if (StringUtils.isEmpty(token)) {
         return answer(call, REFRESH, BAD_REQUEST, 400, "Missing token.");
      }

      try {
         final Auth0TokenGateway.Tokens tokens = tokenGateway.refreshToken(token);
         return answer(call, REFRESH, OK, 200, new TokenResponse(tokens.getAccessToken(), tokens.getRefreshToken(), tokens.getTokenType(), tokens.getExpiresIn()));
      } catch (Auth0Exception | RuntimeException e) {
         return answer(call, REFRESH, isRefused(e) ? SESSION_INVALID : UPSTREAM_UNAVAILABLE, 400, "Unable to refresh token.");
      }
   }

   /**
    * Issues the cookie again as persistent ("stay signed in") or as a browser session.
    *
    * @param body
    *       the body of the request, {@code {"persistent": true|false}}.
    */
   public Answer sessionType(final Call call, final String body) {
      final RefreshCookie cookie = authSettings.getRefreshCookie();
      final Answer refusal = refuse(call, SESSION_TYPE, cookie, true);
      if (refusal != null) {
         return refusal;
      }

      final JsonNode json = parse(body);
      final JsonNode persistent = json == null ? null : json.get("persistent");
      if (persistent == null || !persistent.isBoolean()) {
         return answer(call, SESSION_TYPE, BAD_REQUEST, 400, error(INVALID_REQUEST));
      }

      final Instant now = clock.instant();
      final SessionCheck check = validSession(call, SESSION_TYPE, cookie, now, false);
      if (check.answer != null) {
         return check.answer;
      }
      final RefreshCookie.Session session = check.session;

      final RefreshCookie.Session changed = new RefreshCookie.Session(session.getRefreshToken(), persistent.booleanValue(), session.getIssuedAt(), session.getLastRefresh(), session.getAccessTokenLifetime());

      return answer(call, SESSION_TYPE, OK, 200, Map.of("persistent", changed.isPersistent()), cookie.setCookieHeader(changed, now), false);
   }

   /**
    * Ends the session of this browser: revokes the refresh token, removes the cookie and the HTTP session.
    * Succeeds when there is no session. When Auth0 cannot be reached, the session ends in this browser anyway,
    * the token it had exists nowhere else.
    */
   public Answer logout(final Call call) {
      final RefreshCookie cookie = authSettings.getRefreshCookie();
      final Answer refusal = refuse(call, LOGOUT, cookie, true);
      if (refusal != null) {
         return refusal;
      }

      final String value = call.cookies.apply(cookie.getName());
      if (StringUtils.isEmpty(value)) {
         return answer(call, LOGOUT, OK, 204, null, null, true);
      }

      final RefreshCookie.Session session = cookie.decode(value);
      final boolean revoked = session == null || revoke(session.getRefreshToken());

      return answer(call, LOGOUT, revoked ? OK : OK_REVOKE_FAILED, 204, null, cookie.clearCookieHeader(), true);
   }

   /**
    * Revokes a refresh token the user interface released before kept in the browser.
    * Neither the cookie nor the HTTP session is touched.
    *
    * @param body
    *       the body of the request, {@code {"token": "..."}}.
    */
   public Answer revokeLegacy(final Call call, final String body) {
      final Answer refusal = refuse(call, REVOKE_LEGACY, null, false);
      if (refusal != null) {
         return refusal;
      }

      final String token = text(parse(body), "token");
      if (token == null) {
         return answer(call, REVOKE_LEGACY, BAD_REQUEST, 400, error(INVALID_REQUEST));
      }

      try {
         tokenGateway.revokeToken(token);
      } catch (Auth0Exception | RuntimeException e) {
         if (!isRefused(e)) {
            return answer(call, REVOKE_LEGACY, UPSTREAM_UNAVAILABLE, 503, error(UPSTREAM_UNAVAILABLE));
         }
         // refused: the token is of no use already
      }

      return answer(call, REVOKE_LEGACY, OK, 204, null);
   }

   /**
    * The checks every request of the new shape must pass before anything else happens.
    *
    * @return the refusal, or null when the request may go on.
    */
   private Answer refuse(final Call call, final String endpoint, final RefreshCookie cookie, final boolean needsCookie) {
      if (!AuthCsrfCheck.isAllowed(call.authHeader, call.origin, call.secFetchSite, authSettings.getCorsPolicy())) {
         return answer(call, endpoint, CSRF_REFUSED, 403, error(CSRF_REFUSED));
      }

      if (needsCookie && !cookie.isConfigured()) {
         if (authSettings.reportMissingKey()) {
            log.severe(String.format("The signing key (%s) is not configured, the cookie-based auth endpoints answer 503 until it is set (the same value on all nodes).", DefaultConfigurationProducer.SIGNING_SECRET));
         }
         return answer(call, endpoint, NOT_CONFIGURED, 503, error(NOT_CONFIGURED));
      }

      return null;
   }

   /**
    * Reads the session from the cookie of the request and checks that it is still valid.
    *
    * @param revokeInactive
    *       whether the refresh token of a session that reached its inactivity limit is to be revoked.
    * @return the valid session, or the answer to give when there is none.
    */
   private SessionCheck validSession(final Call call, final String endpoint, final RefreshCookie cookie, final Instant now, final boolean revokeInactive) {
      final String value = call.cookies.apply(cookie.getName());
      if (StringUtils.isEmpty(value)) { // anonymous visitors get here on every page load, Auth0 is not asked
         return new SessionCheck(null, answer(call, endpoint, NO_SESSION, 401, error(NO_SESSION)));
      }

      final RefreshCookie.Session session = cookie.decode(value);
      final RefreshCookie.Validity validity = session == null ? null : cookie.check(session, now);
      if (validity != RefreshCookie.Validity.VALID) {
         if (revokeInactive && validity == RefreshCookie.Validity.INACTIVE) {
            revoke(session.getRefreshToken());
         }
         return new SessionCheck(null, answer(call, endpoint, SESSION_INVALID, 401, error(SESSION_INVALID), cookie.clearCookieHeader(), false));
      }

      return new SessionCheck(session, null);
   }

   /**
    * @return whether the token was revoked, or is known to Auth0 as not valid anymore.
    */
   private boolean revoke(final String refreshToken) {
      try {
         tokenGateway.revokeToken(refreshToken);
         return true;
      } catch (Auth0Exception | RuntimeException e) {
         return isRefused(e);
      }
   }

   private static boolean isRefused(final Exception e) {
      return classify(e) == Failure.REFUSED;
   }

   private static Failure classify(final Exception e) {
      if (e instanceof RateLimitException || !(e instanceof APIException)) { // rate limit, timeout, network, unreadable answer, anything unexpected
         return Failure.UNAVAILABLE;
      }

      final APIException api = (APIException) e;
      final int status = api.getStatusCode();
      final String error = api.getError();
      if (status == 429 || status >= 500) {
         return Failure.UNAVAILABLE;
      }

      if ("invalid_grant".equals(error)) {
         return Failure.REFUSED;
      }

      // e.g. a blocked user; a misconfigured client must not sign anybody out
      if ((status == 401 || status == 403) && error != null && !CLIENT_ERRORS.contains(error)) {
         return Failure.REFUSED;
      }

      return Failure.UNAVAILABLE;
   }

   private static JsonNode parse(final String body) {
      if (body == null || body.isEmpty() || body.length() > MAX_BODY_LENGTH) {
         return null;
      }

      try {
         final JsonNode json = mapper.readTree(body);
         return json != null && json.isObject() ? json : null;
      } catch (Exception e) { // the message could quote the body
         return null;
      }
   }

   private static String text(final JsonNode json, final String field) {
      final JsonNode value = json == null ? null : json.get(field);
      return value != null && value.isTextual() && !value.textValue().isEmpty() ? value.textValue() : null;
   }

   private static Map<String, String> error(final String code) {
      return Map.of("code", code);
   }

   private Answer answer(final Call call, final String endpoint, final String outcome, final int status, final Object entity) {
      return answer(call, endpoint, outcome, status, entity, null, false);
   }

   private Answer answer(final Call call, final String endpoint, final String outcome, final int status, final Object entity, final String setCookie, final boolean invalidateSession) {
      if (log.isLoggable(Level.INFO)) {
         log.info(String.format("Auth event [endpoint=%s, shape=%s, outcome=%s, status=%d, build=%s]",
               endpoint, AuthCsrfCheck.isNewShape(call.authHeader) ? "new" : "old", outcome, status, build(call.uiBuild)));
      }
      return new Answer(status, entity, setCookie, invalidateSession);
   }

   // the value comes from the request, only what a build number or version can consist of gets into the log
   private static String build(final String uiBuild) {
      if (uiBuild == null || uiBuild.trim().isEmpty()) {
         return "-";
      }

      final String trimmed = uiBuild.trim();
      return NOT_BUILD_CHARACTER.matcher(trimmed.length() > MAX_BUILD_LENGTH ? trimmed.substring(0, MAX_BUILD_LENGTH) : trimmed).replaceAll("_");
   }
}
