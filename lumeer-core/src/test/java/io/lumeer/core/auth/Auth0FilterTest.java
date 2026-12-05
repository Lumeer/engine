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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.User;
import io.lumeer.core.facade.SentryFacade;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.storage.api.dao.UserDao;

import com.auth0.exception.Auth0Exception;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Login flow of {@link Auth0Filter} when the identity's unverified email belongs to an existing user.
 */
public class Auth0FilterTest {

   private static final String SECRET = "test-secret";
   private static final String AUTH_ID = "auth0|new-identity";
   private static final String EMAIL = "victim@lumeer.io";
   private static final String ISSUER = "https://lumeer.test/";
   private static final String API = "https://app.lumeer.test/";
   private static final String PROFILE = ISSUER + "userinfo";

   private Auth0Filter filter;
   private AuthenticatedUser authenticatedUser;
   private UserAuth0Utils userAuth0Utils;
   private FilterChain chain;
   private RequestDataKeeper requestDataKeeper;
   private AllowedHostsFilter allowedHostsFilter;
   private final AtomicReference<AuthenticatedUser.AuthUserInfo> session = new AtomicReference<>(new AuthenticatedUser.AuthUserInfo());
   private String token;

   @BeforeEach
   public void setUp() throws Exception {
      authenticatedUser = mock(AuthenticatedUser.class);
      when(authenticatedUser.getAuthUserInfo()).thenAnswer(invocation -> session.get());
      doAnswer(invocation -> {
         session.set(invocation.getArgument(0));
         return null;
      }).when(authenticatedUser).setAuthUserInfo(any());

      userAuth0Utils = mock(UserAuth0Utils.class);
      chain = mock(FilterChain.class);

      final Auth0Filter target = new Auth0Filter();
      set(target, "log", Logger.getLogger(Auth0FilterTest.class.getName()));
      set(target, "authenticatedUser", authenticatedUser);
      set(target, "sentryFacade", mock(SentryFacade.class));
      allowedHostsFilter = mock(AllowedHostsFilter.class);
      when(allowedHostsFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      final HeadersFilter headersFilter = mock(HeadersFilter.class);
      when(headersFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      final OptionsResendVerificationEmailFilter optionsFilter = mock(OptionsResendVerificationEmailFilter.class);
      when(optionsFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      final ResendVerificationEmailFilter resendFilter = mock(ResendVerificationEmailFilter.class);
      when(resendFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      final PublicViewFilter publicViewFilter = mock(PublicViewFilter.class);
      when(publicViewFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      set(target, "allowedHostsFilter", allowedHostsFilter);
      set(target, "headersFilter", headersFilter);
      set(target, "optionsResendVerificationEmailFilter", optionsFilter);
      set(target, "resendVerificationEmailFilter", resendFilter);
      set(target, "publicViewFilter", publicViewFilter);
      requestDataKeeper = new RequestDataKeeper();
      set(target, "requestDataKeeper", requestDataKeeper);
      set(target, "requestSigner", mock(RequestSigner.class));
      set(target, "userAuth0Utils", userAuth0Utils);
      set(target, "skipSecurity", false);
      set(target, "verifier", JWT.require(Algorithm.HMAC256(SECRET)).withIssuer(ISSUER).build());
      final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get(TokenAudiences.AUDIENCES_KEY)).thenReturn(API + ", https://engine.lumeer.test/lumeer-engine");
      set(target, "authSettings", new AuthSettings(configuration));
      final FilterConfig filterConfig = mock(FilterConfig.class);
      when(filterConfig.getServletContext()).thenReturn(mock(ServletContext.class));
      set(target, "filterConfig", filterConfig);

      filter = spy(target);
      final User identity = new User(EMAIL);
      identity.setAuthIds(Set.of(AUTH_ID));
      identity.setEmailVerified(false);
      doReturn(identity).when(filter).getUserInfo(anyString());

      token = JWT.create().withIssuer(ISSUER).withAudience(API, PROFILE).withSubject(AUTH_ID).withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
   }

   @Test
   public void refusedIdentityGetsForbiddenAndIsNotCached() throws Exception {
      doThrow(new UnverifiedEmailException(EMAIL)).when(authenticatedUser).checkUser(anyBoolean());
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(request("/organizations"), res, chain);

      verify(res).sendError(HttpServletResponse.SC_FORBIDDEN, "Verify your email before signing in.");
      verify(chain, never()).doFilter(any(), any());
      assertThat(session.get().user).isNull();
      assertThat(authUserCache()).isEmpty();
      assertThat(refusedTokens()).containsKey(token);
   }

   @Test
   public void sessionDoesNotHoldFreshUncheckedIdentityDuringCheck() throws Exception {
      final AtomicLong lastUpdatedDuringCheck = new AtomicLong(-1);
      doAnswer(invocation -> {
         lastUpdatedDuringCheck.set(session.get().lastUpdated);
         return null;
      }).when(authenticatedUser).checkUser(anyBoolean());

      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      // lastUpdated 0 makes concurrent requests of the session wait for the check instead of using the unchecked identity
      assertThat(lastUpdatedDuringCheck.get()).isZero();
      assertThat(session.get().lastUpdated).isPositive();
   }

   @Test
   public void checkedIdentityIsCachedAndServed() throws Exception {
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(chain).doFilter(any(), any());
      assertThat(authUserCache()).containsKey(token);
      assertThat(session.get().user.getEmail()).isEqualTo(EMAIL);
   }

   @Test
   public void verifiedIdentityIsNotAskedForAgainWithAnotherToken() throws Exception {
      doReturn(verifiedIdentity()).when(filter).getUserInfo(anyString());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      // the user interface comes with a new token after every page load
      final String firstToken = token;
      token = otherToken();
      session.set(new AuthenticatedUser.AuthUserInfo());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(filter, times(1)).getUserInfo(anyString());
      verify(authenticatedUser, times(2)).checkUser(anyBoolean());
      verify(chain, times(2)).doFilter(any(), any());
      assertThat(session.get().user.getEmail()).isEqualTo(EMAIL);
      assertThat(session.get().user.getAuthIds()).containsExactly(AUTH_ID);
      assertThat(session.get().user.isEmailVerified()).isTrue();
      assertThat(session.get().accessToken).isEqualTo(token);
      // each token has its own user object and the taken over identity keeps its age
      assertThat(authUserCache().get(token).user).isNotSameAs(authUserCache().get(firstToken).user);
      assertThat(authUserCache().get(token).lastUpdated).isEqualTo(authUserCache().get(firstToken).lastUpdated);
   }

   @Test
   public void unverifiedIdentityIsAskedForWithEveryToken() throws Exception {
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      token = otherToken();
      session.set(new AuthenticatedUser.AuthUserInfo());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(filter, times(2)).getUserInfo(anyString());
   }

   @Test
   public void oldIdentityIsAskedForAgain() throws Exception {
      doReturn(verifiedIdentity()).when(filter).getUserInfo(anyString());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      // the answer of the identity provider is eleven minutes old
      knownIdentities().put(AUTH_ID, new Auth0Filter.KnownIdentity(verifiedIdentity(), System.currentTimeMillis() - 11L * 60 * 1000));
      token = otherToken();
      session.set(new AuthenticatedUser.AuthUserInfo());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(filter, times(2)).getUserInfo(anyString());
   }

   @Test
   public void identityOfAnotherSubjectIsNotTakenOver() throws Exception {
      doReturn(verifiedIdentity()).when(filter).getUserInfo(anyString());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      token = JWT.create().withIssuer(ISSUER).withAudience(API, PROFILE).withSubject("auth0|somebody-else").withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
      session.set(new AuthenticatedUser.AuthUserInfo());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(filter, times(2)).getUserInfo(anyString());
   }

   @Test
   public void tokenOfAnotherIssuerIsRefused() throws Exception {
      token = JWT.create().withIssuer("https://somebody-else.test/").withAudience(API, PROFILE).withSubject(AUTH_ID)
                 .withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(request("/organizations"), res, chain);

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, never()).doFilter(any(), any());
      verify(filter, never()).getUserInfo(anyString());
   }

   @Test
   public void tokenForAnotherApiIsRefused() throws Exception {
      // signed by the same identity provider for the same user, but for another application
      token = JWT.create().withIssuer(ISSUER).withAudience("https://other-api.test/", PROFILE).withSubject(AUTH_ID)
                 .withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(request("/organizations"), res, chain);

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, never()).doFilter(any(), any());
      verify(filter, never()).getUserInfo(anyString());
   }

   @Test
   public void tokenWithoutAudienceIsRefused() throws Exception {
      token = JWT.create().withIssuer(ISSUER).withSubject(AUTH_ID).withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(request("/organizations"), res, chain);

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, never()).doFilter(any(), any());
   }

   @Test
   public void tokenOfTheLoginWithPasswordIsAccepted() throws Exception {
      token = JWT.create().withIssuer(ISSUER).withAudience("https://engine.lumeer.test/lumeer-engine", PROFILE).withSubject(AUTH_ID)
                 .withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));

      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      verify(chain).doFilter(any(), any());
   }

   @Test
   public void knownIdentityIsNotGivenToTokenWithoutAccessToProfile() throws Exception {
      setField(filter, "authSettings", new AuthSettings(mock(DefaultConfigurationProducer.class))); // audience not checked
      doReturn(verifiedIdentity()).when(filter).getUserInfo(anyString());
      filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain);

      // a token of the same user for another API, the identity provider does not answer for it
      token = JWT.create().withIssuer(ISSUER).withAudience("https://other-api.test/").withSubject(AUTH_ID)
                 .withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
      doThrow(new Auth0Exception("Unauthorized")).when(filter).getUserInfo(token);
      session.set(new AuthenticatedUser.AuthUserInfo());
      final HttpServletResponse res = mock(HttpServletResponse.class);
      filter.doFilter(request("/organizations"), res, chain);

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, times(1)).doFilter(any(), any());
   }

   private static User verifiedIdentity() {
      final User identity = new User(EMAIL);
      identity.setAuthIds(Set.of(AUTH_ID));
      identity.setEmailVerified(true);
      return identity;
   }

   private static String otherToken() {
      return JWT.create().withIssuer(ISSUER).withAudience(API, PROFILE).withSubject(AUTH_ID).withClaim("serial", 2).withExpiresAt(Instant.now().plusSeconds(3600)).sign(Algorithm.HMAC256(SECRET));
   }

   @SuppressWarnings("unchecked")
   private Map<String, Auth0Filter.KnownIdentity> knownIdentities() throws Exception {
      return (Map<String, Auth0Filter.KnownIdentity>) get("knownIdentities");
   }

   @Test
   public void failedCheckClearsSession() throws Exception {
      doThrow(new IllegalStateException("database down")).when(authenticatedUser).checkUser(anyBoolean());

      assertThatThrownBy(() -> filter.doFilter(request("/organizations"), mock(HttpServletResponse.class), chain))
            .isInstanceOf(IllegalStateException.class);

      verify(chain, never()).doFilter(any(), any());
      assertThat(session.get().user).isNull();
      assertThat(authUserCache()).isEmpty();
      assertThat(refusedTokens()).isEmpty();
   }

   @Test
   public void refusedIdentityCanResendVerificationEmail() throws Exception {
      doThrow(new UnverifiedEmailException(EMAIL)).when(authenticatedUser).checkUser(anyBoolean());
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(request("/users/current/resend"), res, chain);

      verify(userAuth0Utils).resendVerificationEmail(AUTH_ID);
      verify(res).setStatus(HttpServletResponse.SC_OK);
      verify(chain, never()).doFilter(any(), any());
      assertThat(session.get().user).isNull();
   }

   @Test
   public void waitingRequestOfRefusedTokenGetsForbidden() throws Exception {
      refusedTokens().put(token, System.currentTimeMillis());

      final HttpServletResponse res = waitForCheckInAnotherSession();

      verify(res).sendError(HttpServletResponse.SC_FORBIDDEN, "Verify your email before signing in.");
      verify(chain, never()).doFilter(any(), any());
   }

   @Test
   public void waitingRequestOfFailedCheckGetsUnauthorized() throws Exception {
      final HttpServletResponse res = waitForCheckInAnotherSession();

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, never()).doFilter(any(), any());
   }

   /**
    * A signature authorizes the project content download only. Anywhere else the request needs a regular login,
    * even when the signature itself is valid for that path.
    */
   @Test
   public void signatureOnOtherPathDoesNotAuthenticate() throws Exception {
      final String userId = "5f0000000000000000000001";
      final String path = "/users/current";
      final long expires = Instant.now().plusSeconds(60).getEpochSecond();

      final DefaultConfigurationProducer configurationProducer = mock(DefaultConfigurationProducer.class);
      when(configurationProducer.get(DefaultConfigurationProducer.SIGNING_SECRET)).thenReturn(SECRET);
      final UserDao userDao = mock(UserDao.class);
      when(userDao.getUserById(userId)).thenReturn(new User(EMAIL));
      final RequestSigner requestSigner = new RequestSigner();
      setField(requestSigner, "configurationProducer", configurationProducer);
      setField(requestSigner, "userDao", userDao);
      setField(filter, "requestSigner", requestSigner);

      final Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      final String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal((path + "\n" + userId + "\n" + expires).getBytes(StandardCharsets.UTF_8)));

      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getMethod()).thenReturn("GET");
      when(req.getPathInfo()).thenReturn(path);
      when(req.getRequestURI()).thenReturn("/lumeer-engine/rest" + path);
      when(req.getParameter(RequestSigner.USER_PARAM)).thenReturn(userId);
      when(req.getParameter(RequestSigner.EXPIRES_PARAM)).thenReturn(String.valueOf(expires));
      when(req.getParameter(RequestSigner.SIGNATURE_PARAM)).thenReturn(signature);
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(req, res, chain);

      verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(chain, never()).doFilter(any(), any());
      assertThat(session.get().user).isNull();
   }

   /**
    * The routes with the content of public projects are served as a guest, whatever the request or the session carries.
    */
   @Test
   public void publicRequestIsServedAsGuest() throws Exception {
      setField(filter, "publicViewFilter", new PublicViewFilter());
      final User sessionUser = new User(EMAIL);
      session.get().user = sessionUser;
      final HttpServletRequest req = request("/p/organizations/5f0000000000000000000001/projects/5f0000000000000000000002/tasks");
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(req, res, chain);

      assertThat(requestDataKeeper.isGuest()).isTrue();
      verify(chain).doFilter(req, res);
      verify(authenticatedUser, never()).checkUser(anyBoolean());
      verify(authenticatedUser, never()).setAuthUserInfo(any());
      assertThat(session.get().user).isSameAs(sessionUser);
   }

   @Test
   public void publicRequestIsGuestBeforeFiltersAreInitialized() throws Exception {
      final AtomicReference<Boolean> guestDuringInit = new AtomicReference<>();
      doAnswer(invocation -> {
         guestDuringInit.set(requestDataKeeper.isGuest());
         return null;
      }).when(allowedHostsFilter).init(any());

      filter.doFilter(request("/p/organizations/5f0000000000000000000001/projects/5f0000000000000000000002"), mock(HttpServletResponse.class), chain);

      assertThat(guestDuringInit.get()).isTrue();
   }

   @Test
   public void publicRequestWithTestUserIsServedAsGuest() throws Exception {
      setField(filter, "publicViewFilter", new PublicViewFilter());
      setField(filter, "skipSecurity", true);
      final HttpServletRequest req = request("/p/organizations/5f0000000000000000000001/projects/5f0000000000000000000002/documents");
      when(req.getHeader("Test-User")).thenReturn("somebody@lumeer.io");
      final HttpServletResponse res = mock(HttpServletResponse.class);

      filter.doFilter(req, res, chain);

      assertThat(requestDataKeeper.isGuest()).isTrue();
      verify(chain).doFilter(req, res);
      verify(authenticatedUser, never()).checkUser(anyBoolean());
      verify(authenticatedUser, never()).setAuthUserInfo(any());
   }

   @Test
   public void otherRequestsAreNotGuests() throws Exception {
      setField(filter, "publicViewFilter", new PublicViewFilter());

      for (final String path : new String[] { "/organizations", "/templates", "/templates/data/5f0000000000000000000001/5f0000000000000000000002", "/projects/p/1", "/pusher" }) {
         filter.doFilter(request(path), mock(HttpServletResponse.class), chain);
      }

      assertThat(requestDataKeeper.isGuest()).isFalse();
   }

   /**
    * Simulates a request arriving while another session checks the same token, the check ends without caching the user.
    */
   private HttpServletResponse waitForCheckInAnotherSession() throws Exception {
      final Semaphore checkInProgress = new Semaphore(0);
      semaphores().put(token, checkInProgress);
      final HttpServletResponse res = mock(HttpServletResponse.class);
      final HttpServletRequest req = request("/organizations");

      final CompletableFuture<Void> waiting = CompletableFuture.runAsync(() -> {
         try {
            filter.doFilter(req, res, chain);
         } catch (Exception e) {
            throw new RuntimeException(e);
         }
      });
      while (!checkInProgress.hasQueuedThreads()) {
         Thread.sleep(10);
      }
      checkInProgress.release();
      waiting.get(10, TimeUnit.SECONDS);
      return res;
   }

   private HttpServletRequest request(final String path) {
      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getMethod()).thenReturn("GET");
      when(req.getPathInfo()).thenReturn(path);
      when(req.getRequestURI()).thenReturn("/lumeer-engine/rest" + path);
      when(req.getHeader("Authorization")).thenReturn("Bearer " + token);
      when(req.getSession(true)).thenReturn(mock(HttpSession.class));
      return req;
   }

   @SuppressWarnings("unchecked")
   private Map<String, AuthenticatedUser.AuthUserInfo> authUserCache() throws Exception {
      return (Map<String, AuthenticatedUser.AuthUserInfo>) get("authUserCache");
   }

   @SuppressWarnings("unchecked")
   private Map<String, Long> refusedTokens() throws Exception {
      return (Map<String, Long>) get("refusedTokens");
   }

   @SuppressWarnings("unchecked")
   private Map<String, Semaphore> semaphores() throws Exception {
      return (Map<String, Semaphore>) get("semaphores");
   }

   private Object get(final String name) throws Exception {
      final Field field = Auth0Filter.class.getDeclaredField(name);
      field.setAccessible(true);
      return field.get(filter);
   }

   private static void set(final Object target, final String name, final Object value) throws Exception {
      final Field field = Auth0Filter.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
   }

   private static void setField(final Object target, final String name, final Object value) throws Exception {
      Class<?> type = target.getClass();
      while (true) {
         try {
            final Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
            return;
         } catch (NoSuchFieldException e) {
            type = type.getSuperclass();
            if (type == null) {
               throw e;
            }
         }
      }
   }
}
