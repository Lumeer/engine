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

import io.lumeer.api.model.User;
import io.lumeer.core.facade.SentryFacade;

import com.auth0.client.auth.AuthAPI;
import com.auth0.exception.Auth0Exception;
import com.auth0.json.auth.UserInfo;
import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.net.Request;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import jakarta.inject.Inject;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@WebFilter(urlPatterns = "/*")
public class Auth0Filter implements Filter {

   /** the environment variable that switches the authentication off when set, used by tests */
   public static final String SKIP_SECURITY = "SKIP_SECURITY";
   public static final String DOMAIN_PARAMETER = "com.auth0.domain";
   public static final String BACKEND_CLIENT_ID_PARAMETER = "com.auth0.backend.clientId";
   public static final String BACKEND_CLIENT_SECRET_PARAMETER = "com.auth0.backend.clientSecret";

   private static final long TOKEN_REFRESH_PERIOD = 10L * 60 * 1000; // 10 minutes
   private static final String UNVERIFIED_EMAIL_MESSAGE = "Verify your email before signing in.";
   private static final long UNVERIFIED_TOKEN_REFRESH_PERIOD = 10L * 1000; // 10 minutes

   @Inject
   private Logger log;

   @Inject
   private AuthenticatedUser authenticatedUser;

   @Inject
   private SentryFacade sentryFacade;

   @Inject
   private AllowedHostsFilter allowedHostsFilter;

   @Inject
   private HeadersFilter headersFilter;

   @Inject
   private OptionsResendVerificationEmailFilter optionsResendVerificationEmailFilter;

   @Inject
   private ResendVerificationEmailFilter resendVerificationEmailFilter;

   @Inject
   private PublicViewFilter publicViewFilter;

   @Inject
   private RequestDataKeeper requestDataKeeper;

   @Inject
   private RequestSigner requestSigner;

   @Inject
   private UserAuth0Utils userAuth0Utils;

   @Inject
   private AuthSettings authSettings;

   private FilterConfig filterConfig;

   private Map<String, AuthenticatedUser.AuthUserInfo> authUserCache = new ConcurrentHashMap<>();
   private Map<String, Semaphore> semaphores = new ConcurrentHashMap<>();
   // tokens whose identity was refused because of an unverified email, with the time of the refusal
   private Map<String, Long> refusedTokens = new ConcurrentHashMap<>();
   // what the identity provider said about the users with a verified email, by the subject of their tokens.
   // The user interface gets a new access token with every page load, asking the identity provider about
   // each of them runs into its rate limit; the signature of the token already proves whose it is.
   private Map<String, KnownIdentity> knownIdentities = new ConcurrentHashMap<>();

   private JWTVerifier verifier = null;
   private String domain;
   private String clientId;
   private String clientSecret;

   private ExecutorService executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(1), new ThreadPoolExecutor.DiscardPolicy());

   private AtomicLong lastCheck = new AtomicLong(System.currentTimeMillis());

   private boolean skipSecurity = System.getenv(SKIP_SECURITY) != null;

   @Override
   public void init(final FilterConfig filterConfig) {
      this.filterConfig = filterConfig;

      if (!skipSecurity) {
         domain = filterConfig.getServletContext().getInitParameter(DOMAIN_PARAMETER);
         clientId = filterConfig.getServletContext().getInitParameter("com.auth0.clientId");
         clientSecret = filterConfig.getServletContext().getInitParameter("com.auth0.clientSecret");
         verifier = AuthenticationControllerProvider.getVerifier(domain);
      }
   }

   private void initFilters() throws ServletException {
      userAuth0Utils.setDomain(domain);
      userAuth0Utils.setClientId(clientId);
      userAuth0Utils.setClientSecret(clientSecret);
      userAuth0Utils.setBackendClientId(filterConfig.getServletContext().getInitParameter(BACKEND_CLIENT_ID_PARAMETER));
      userAuth0Utils.setBackendClientSecret(filterConfig.getServletContext().getInitParameter(BACKEND_CLIENT_SECRET_PARAMETER));
      userAuth0Utils.setRedirectUri(filterConfig.getServletContext().getInitParameter("com.auth0.redirectUri"));
      userAuth0Utils.setAudience(filterConfig.getServletContext().getInitParameter("com.auth0.audience"));

      allowedHostsFilter.init(filterConfig);
      headersFilter.init(filterConfig);
      optionsResendVerificationEmailFilter.init(filterConfig);
      resendVerificationEmailFilter.init(filterConfig);
   }

   private void nextFilter(final ServletRequest servletRequest, final HttpServletResponse res, final FilterChain filterChain) throws IOException, ServletException {
      try {
         filterChain.doFilter(servletRequest, res);
      } catch (RuntimeException e) {
         log.log(Level.SEVERE, "Unable to serve request: ", e);
         sentryFacade.reportError(e);
         res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getLocalizedMessage());
      }
   }

   @Override
   public void doFilter(final ServletRequest servletRequest, final ServletResponse servletResponse, final FilterChain filterChain) throws IOException, ServletException {
      final HttpServletRequest req = (HttpServletRequest) servletRequest;
      final HttpServletResponse res = (HttpServletResponse) servletResponse;

      // must be the first step, nothing in such a request may be evaluated as a real user, not even the initialization of the filters
      if (PublicViewFilter.isPublicView(req)) {
         requestDataKeeper.markGuest();
      }

      // clean caches in a background thread, only one task at a time, checks for clean interval of 60s
      executor.submit(this::cleanCache);

      log.log(Level.INFO, String.format("Http Request [%s %s %s %d]", req.getMethod(), req.getRequestURI(), req.getRemoteAddr(), req.getContentLengthLong()));

      initFilters();
      FilterResult result;

      result = allowedHostsFilter.doFilter(req, res);
      if (result == FilterResult.BREAK) {
         return;
      } else if (result == FilterResult.NEXT) {
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      result = headersFilter.doFilter(req, res);
      if (result == FilterResult.BREAK) {
         return;
      } else if (result == FilterResult.NEXT) {
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      result = optionsResendVerificationEmailFilter.doFilter(req, res);
      if (result == FilterResult.BREAK) {
         return;
      } else if (result == FilterResult.NEXT) {
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      if (req.getMethod().equals("OPTIONS")) {
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      result = publicViewFilter.doFilter(req, res);
      if (result == FilterResult.BREAK) {
         return;
      } else if (result == FilterResult.NEXT) {
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      if (requestSigner.isSigned(req)) {
         serveSignedRequest(req, res, filterChain);
         return;
      }

      if (skipSecurity) {
         fakeUserLogin(req); // try to consume test user from request header
         filterChain.doFilter(servletRequest, servletResponse);
         return;
      }

      if (req.getPathInfo() == null || !shouldSkipAuthentication(req)) {
         final String accessToken = getAccessToken(req);

         // we do not have the token at all, or we failed to obtain verifier
         if (accessToken == null || verifier == null) {
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
         }

         // we failed to verify the token
         final DecodedJWT jwt;
         try {
            jwt = JWT.decode(accessToken);
            verifier.verify(jwt.getToken());
         } catch (Exception e) {
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
         }

         // the token was issued for another API of the identity provider
         if (!authSettings.getTokenAudiences().accepts(jwt.getAudience())) {
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
         }

         // the token is expired
         if (Instant.now().isAfter(jwt.getExpiresAt().toInstant())) {
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
         }

         // we are safe to go, make sure we have user info
         final AuthenticatedUser.AuthUserInfo authUserInfo = getAuthenticatedUser(accessToken);

         if (!accessToken.equals(authUserInfo.accessToken) || authUserInfo.user == null ||
               (authUserInfo.lastUpdated + TOKEN_REFRESH_PERIOD <= System.currentTimeMillis()) ||
               (!authUserInfo.user.isEmailVerified() && authUserInfo.lastUpdated + UNVERIFIED_TOKEN_REFRESH_PERIOD <= System.currentTimeMillis())) {
            final Semaphore s = semaphores.computeIfAbsent(accessToken, key -> new Semaphore(1));
            final boolean firstLogin = authUserInfo.user == null;
            if (s.tryAcquire()) { // only one thread must do that at the same time
               try {
                  final AuthenticatedUser.AuthUserInfo newAuthUserInfo = new AuthenticatedUser.AuthUserInfo();

                  // what is known about the user from another token of theirs is as good as a new answer,
                  // as long as it is not older than an answer kept for a single token may get
                  // but only for a token the identity provider would answer for: one issued for another API
                  // has no access to the user's profile and must not get it from here
                  final KnownIdentity known = givesAccessToProfile(jwt) ? knownIdentity(jwt.getSubject()) : null;
                  if (known != null) {
                     newAuthUserInfo.user = known.toUser();
                  }

                  // try to get user info 3 times in a row with 500ms delays
                  for (int i = 0; i < 3 && newAuthUserInfo.user == null; i++) {
                     try {
                        newAuthUserInfo.user = getUserInfo(accessToken);
                        rememberIdentity(jwt.getSubject(), newAuthUserInfo.user);
                     } catch (Auth0Exception a0e) {
                        try {
                           Thread.sleep(500);
                        } catch (InterruptedException ie) {
                           // NOP
                        }
                     }
                  }

                  // we still could not get user info
                  if (newAuthUserInfo.user == null) {
                     res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                     s.release();
                     return;
                  }

                  newAuthUserInfo.accessToken = accessToken;
                  // lastUpdated stays 0 until the check passes, so that concurrent requests of this session
                  // wait for the check on the semaphore instead of running with the unchecked user
                  authenticatedUser.setAuthUserInfo(newAuthUserInfo);
                  try {
                     authenticatedUser.checkUser(firstLogin);
                  } catch (UnverifiedEmailException e) {
                     authUserCache.remove(accessToken);
                     refusedTokens.put(accessToken, System.currentTimeMillis());
                     authenticatedUser.setAuthUserInfo(new AuthenticatedUser.AuthUserInfo());
                     refuseUnverifiedUser(req, res, newAuthUserInfo.user);
                     return;
                  } catch (RuntimeException e) {
                     authUserCache.remove(accessToken);
                     authenticatedUser.setAuthUserInfo(new AuthenticatedUser.AuthUserInfo());
                     throw e;
                  }
                  // an identity taken over keeps its age, so that it is asked for again in time
                  newAuthUserInfo.lastUpdated = known != null ? known.fetchedAt : System.currentTimeMillis();
                  refusedTokens.remove(accessToken);
                  // cache the user only after the check passed, the requests waiting for it must not run with an unchecked user
                  authUserCache.put(accessToken, newAuthUserInfo);
               } finally {
                  s.release();
               }
            } else {
               try {
                  s.acquire();
                  s.release();
                  // we might have a different session id for the same user
                  if (authenticatedUser.getAuthUserInfo().user == null) {
                     AuthenticatedUser.AuthUserInfo newAuthUserInfo = authUserCache.get(accessToken);
                     if (newAuthUserInfo == null) { // the check in the first session failed
                        if (refusedTokens.containsKey(accessToken)) {
                           res.sendError(HttpServletResponse.SC_FORBIDDEN, UNVERIFIED_EMAIL_MESSAGE);
                        } else {
                           res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                        }
                        return;
                     }
                     authenticatedUser.setAuthUserInfo(newAuthUserInfo);
                     // we do not need to check the user again, it was already done in the first session
                  }
               } catch (InterruptedException ie) {
                  // do nothing
               }
            }
         }

      }

      result = resendVerificationEmailFilter.doFilter(req, res);
      if (result == FilterResult.BREAK) {
         return;
      }

      try {
         filterChain.doFilter(servletRequest, servletResponse);
      } catch (RuntimeException e) {
         log.log(Level.SEVERE, "Unable to serve request: ", e);
         sentryFacade.reportError(e);
         res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getLocalizedMessage());
      }
   }

   /**
    * Serves a request authorized by a short-term signed URL (e.g. a download link opened directly by the browser)
    * as the user it was signed for. The session's own user is restored afterwards, the link might have been
    * opened in a browser where somebody else is logged in.
    */
   private void serveSignedRequest(final HttpServletRequest req, final HttpServletResponse res, final FilterChain filterChain) throws IOException, ServletException {
      final User user = requestSigner.verify(req);
      if (user == null) {
         res.sendError(HttpServletResponse.SC_FORBIDDEN);
         return;
      }

      final AuthenticatedUser.AuthUserInfo sessionAuthUserInfo = authenticatedUser.getAuthUserInfo();
      final AuthenticatedUser.AuthUserInfo signedAuthUserInfo = new AuthenticatedUser.AuthUserInfo();
      signedAuthUserInfo.user = user;
      signedAuthUserInfo.lastUpdated = System.currentTimeMillis();
      authenticatedUser.setAuthUserInfo(signedAuthUserInfo);

      try {
         filterChain.doFilter(req, res);
      } catch (RuntimeException e) {
         log.log(Level.SEVERE, "Unable to serve request: ", e);
         sentryFacade.reportError(e);
         res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getLocalizedMessage());
      } finally {
         authenticatedUser.setAuthUserInfo(sessionAuthUserInfo);
      }
   }

   private boolean shouldSkipAuthentication(HttpServletRequest req) {
      return req.getPathInfo().startsWith("/paymentNotify/") || req.getPathInfo().startsWith("/auth/") || req.getPathInfo().startsWith("/users/login") || req.getPathInfo().startsWith("/templates/");
   }

   private AuthenticatedUser.AuthUserInfo getAuthenticatedUser(final String accessToken) {
      AuthenticatedUser.AuthUserInfo authUserInfo = authenticatedUser.getAuthUserInfo();
      if (authUserInfo.user == null && authUserCache.containsKey(accessToken)) {
         authUserInfo = authUserCache.get(accessToken);
         authenticatedUser.setAuthUserInfo(authUserInfo);
      }
      return authUserInfo;
   }

   @Override
   public void destroy() {

   }

   private String getAccessToken(final HttpServletRequest request) {
      final String bearer = request.getHeader("Authorization");
      if (bearer != null) {
         final String accessToken = bearer.substring(bearer.indexOf("Bearer") + 7).trim();
         // workaround, until Auth0 adds Jakarta support
         // SessionUtils.set((javax.servlet.http.HttpServletRequest) request, "accessToken", accessToken);
         request.getSession(true).setAttribute("accessToken", accessToken);
         return accessToken;
      }

      return null;
   }

   private void fakeUserLogin(final HttpServletRequest request) {
      final String userId = request.getHeader("Test-User");
      if (StringUtils.isNotEmpty(userId)) {
         final AuthenticatedUser.AuthUserInfo authUserInfo = getAuthenticatedUser(userId);

         if (authUserInfo.user == null) {
            final AuthenticatedUser.AuthUserInfo newAuthUserInfo = new AuthenticatedUser.AuthUserInfo();
            newAuthUserInfo.user = new User(userId, userId, userId, Collections.emptySet());
            newAuthUserInfo.user.setAuthIds(Set.of("TEST:" + userId));
            newAuthUserInfo.user.setEmailVerified(true);
            newAuthUserInfo.accessToken = userId;
            newAuthUserInfo.lastUpdated = System.currentTimeMillis();
            authUserCache.put(userId, newAuthUserInfo);
            authenticatedUser.setAuthUserInfo(newAuthUserInfo);
            authenticatedUser.checkUser(true);
         }
      }
   }

   User getUserInfo(final String accessToken) throws Auth0Exception { // package-private for tests
      final AuthAPI auth0 = new AuthAPI(domain, clientId, clientSecret);
      final Request<UserInfo> info = auth0.userInfo(accessToken);
      final Map<String, Object> values = info.execute().getValues();
      final String nickname = (String) values.get("nickname");
      final String sub = (String) values.get("sub");
      final String name = (String) values.get("name");
      final String email = (String) values.get("email");
      final Boolean emailVerified = (Boolean) values.get("email_verified");
      final User user = new User(email == null ? (sub.startsWith("google-oauth2") ? nickname + "@gmail.com" : name) : email);
      user.setAuthIds(new HashSet<>(Arrays.asList(sub)));
      user.setName(name);
      user.setEmailVerified(emailVerified != null && emailVerified);

      return user;
   }

   /**
    * Responds to a request whose identity was refused because its unverified email belongs to an existing user.
    * The only thing such an identity can do is to ask for another verification email.
    */
   private void refuseUnverifiedUser(final HttpServletRequest req, final HttpServletResponse res, final User identity) throws IOException {
      if (req.getPathInfo() == null || !req.getPathInfo().startsWith("/users/current/resend")) {
         res.sendError(HttpServletResponse.SC_FORBIDDEN, UNVERIFIED_EMAIL_MESSAGE);
         return;
      }

      try {
         userAuth0Utils.resendVerificationEmail(identity.getAuthIds().iterator().next());
         res.setStatus(HttpServletResponse.SC_OK);
      } catch (Auth0Exception e) {
         res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getLocalizedMessage());
      }
   }

   // the identity provider adds the audience of its profile endpoint to the tokens it answers that endpoint for
   static boolean givesAccessToProfile(final DecodedJWT jwt) {
      final String issuer = jwt.getIssuer();
      return issuer != null && jwt.getAudience() != null && jwt.getAudience().contains(issuer + "userinfo");
   }

   private KnownIdentity knownIdentity(final String subject) {
      final KnownIdentity known = subject == null ? null : knownIdentities.get(subject);
      return known != null && known.fetchedAt + TOKEN_REFRESH_PERIOD > System.currentTimeMillis() ? known : null;
   }

   // only for a verified email: an unverified one is asked for again every few seconds, until it gets verified
   private void rememberIdentity(final String subject, final User user) {
      if (subject == null) {
         return;
      }
      if (user.isEmailVerified() && user.getAuthIds() != null && user.getAuthIds().contains(subject)) {
         knownIdentities.put(subject, new KnownIdentity(user, System.currentTimeMillis()));
      } else {
         knownIdentities.remove(subject);
      }
   }

   /**
    * The answer of the identity provider about a user and the time it was given at.
    */
   static final class KnownIdentity {
      private final String email;
      private final String name;
      private final Set<String> authIds;
      final long fetchedAt;

      KnownIdentity(final User user, final long fetchedAt) {
         this.email = user.getEmail();
         this.name = user.getName();
         this.authIds = new HashSet<>(user.getAuthIds());
         this.fetchedAt = fetchedAt;
      }

      // a new object every time, the user of a session gets changed when it is checked
      User toUser() {
         final User user = new User(email);
         user.setAuthIds(new HashSet<>(authIds));
         user.setName(name);
         user.setEmailVerified(true);
         return user;
      }
   }

   private void cleanCache() {
      if (lastCheck.get() + 60_000 < System.currentTimeMillis()) {
         lastCheck.set(System.currentTimeMillis());

         knownIdentities.values().removeIf(known -> known.fetchedAt + TOKEN_REFRESH_PERIOD <= System.currentTimeMillis());

         // the refusal is needed only by the requests that waited for the check
         refusedTokens.values().removeIf(refusedAt -> refusedAt + 60_000 < System.currentTimeMillis());

         for (final String accessToken : authUserCache.keySet()) {
            final DecodedJWT jwt;
            try {
               jwt = JWT.decode(accessToken);

               if (Instant.now().isAfter(jwt.getExpiresAt().toInstant())) {
                  removeFromCache(accessToken);
               }
            } catch (Exception e) {
               removeFromCache(accessToken);
            }
         }
      }
   }

   private void removeFromCache(final String accessToken) {
      authUserCache.remove(accessToken);
      semaphores.remove(accessToken);
   }
}
