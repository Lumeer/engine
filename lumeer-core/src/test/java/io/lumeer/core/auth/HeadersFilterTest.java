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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.lumeer.core.facade.SentryFacade;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Cross-origin answers of {@link HeadersFilter}: only the configured origins get credentialed access,
 * the public routes stay reachable from anywhere without credentials.
 */
public class HeadersFilterTest {

   private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";
   private static final String ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials";
   private static final String ALLOW_HEADERS = "Access-Control-Allow-Headers";
   private static final String ALLOW_METHODS = "Access-Control-Allow-Methods";
   private static final String EXPOSE_HEADERS = "Access-Control-Expose-Headers";
   private static final String MAX_AGE = "Access-Control-Max-Age";

   private static final String APP = "https://app.example.com";
   private static final String OTHER = "https://other.example.com";
   private static final String FIVE_HEADERS = "authorization, content-type, x-lumeer-correlation-id, x-lumeer-locale, x-lumeer-timezone";

   private final List<String> logLines = new ArrayList<>();
   private final Handler logHandler = new Handler() {
      @Override
      public void publish(final LogRecord record) {
         logLines.add(record.getMessage());
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
   };

   @BeforeEach
   public void setUp() {
      Logger.getLogger(CorsPolicy.class.getName()).addHandler(logHandler);
   }

   @AfterEach
   public void tearDown() {
      Logger.getLogger(CorsPolicy.class.getName()).removeHandler(logHandler);
   }

   @Test
   public void allowListedOriginIsEchoedWithCredentials() throws Exception {
      final Response res = new Response();

      final FilterResult result = filter(APP, "true").doFilter(request("GET", "/organizations", APP), res.mock);

      assertThat(result).isEqualTo(FilterResult.CONTINUE);
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
      assertThat(res.header(ALLOW_METHODS)).isEqualTo("GET, POST, PUT, DELETE, PATCH");
      assertThat(res.header(EXPOSE_HEADERS)).isEqualTo("X-Lumeer-Start-Timestamp");
      assertThat(res.headers("Vary")).containsExactly("Origin");
   }

   @Test
   public void oneOfMoreConfiguredOriginsIsEchoedAlone() throws Exception {
      final Response res = new Response();

      filter(" " + OTHER + " ,http://localhost:7000,  " + APP, "true").doFilter(request("GET", "/organizations", APP), res.mock);

      assertThat(res.headers(ALLOW_ORIGIN)).containsExactly(APP);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
   }

   @Test
   public void configuredOriginIsNormalized() throws Exception {
      final Response res = new Response();

      filter("HTTPS://App.Example.com/", "true").doFilter(request("GET", "/organizations", APP), res.mock);

      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
   }

   @Test
   public void unlistedOriginGetsNoCorsHeadersWhenEnforced() throws Exception {
      final Response res = new Response();

      final FilterResult result = filter(APP, "true").doFilter(request("GET", "/organizations", OTHER), res.mock);

      assertThat(result).isEqualTo(FilterResult.CONTINUE);
      assertNoCorsHeaders(res);
      assertThat(res.headers("Vary")).containsExactly("Origin");
      assertThat(res.header("X-Frame-Options")).isEqualTo("DENY");
   }

   @Test
   public void unlistedOriginInReportOnlyModeIsServedAsBeforeAndLoggedOnce() throws Exception {
      final AuthSettings node = new AuthSettings(configuration(APP, "false"));
      final HeadersFilter filter = filter(node);
      final Response res = new Response();
      final HttpServletRequest req = request("GET", "/organizations", OTHER);
      when(req.getHeader("Access-Control-Request-Headers")).thenReturn("x-one");

      filter.doFilter(req, res.mock);
      filter.doFilter(request("GET", "/collections", OTHER), new Response().mock);
      // another session on the same node
      filter(node).doFilter(request("GET", "/collections", OTHER), new Response().mock);

      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(OTHER);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
      assertThat(res.header(ALLOW_METHODS)).isEqualTo("GET, POST, PUT, DELETE, PATCH");
      assertThat(res.header(EXPOSE_HEADERS)).isEqualTo("X-Lumeer-Start-Timestamp");
      assertThat(res.header(ALLOW_HEADERS)).isEqualTo("x-one");
      assertThat(res.headers("Vary")).containsExactly("Origin");
      assertThat(logLines.stream().filter(line -> line.contains(OTHER)).collect(Collectors.toList())).hasSize(1);
   }

   @Test
   public void allowListedOriginIsNotReportedInReportOnlyMode() throws Exception {
      final Response res = new Response();

      filter(APP, "false").doFilter(request("GET", "/organizations", APP), res.mock);

      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(logLines.stream().filter(line -> line.contains("would be refused")).collect(Collectors.toList())).isEmpty();
   }

   @Test
   public void emptyListAllowsNoOriginWhenEnforced() throws Exception {
      for (final String list : new String[] { "", "  ", " , ," }) {
         final Response res = new Response();

         filter(list, "true").doFilter(request("GET", "/organizations", APP), res.mock);

         assertNoCorsHeaders(res);
      }
   }

   @Test
   public void missingSwitchMeansEnforceAndMissingListMeansEmpty() throws Exception {
      final Response unlisted = new Response();
      filter(APP, null).doFilter(request("GET", "/organizations", OTHER), unlisted.mock);
      assertNoCorsHeaders(unlisted);

      final Response noList = new Response();
      filter(null, null).doFilter(request("GET", "/organizations", APP), noList.mock);
      assertNoCorsHeaders(noList);
   }

   @Test
   public void onlyExplicitFalseSwitchesToReportOnly() throws Exception {
      for (final String value : new String[] { "", "no", "0", "off", "report" }) {
         final Response res = new Response();
         filter(APP, value).doFilter(request("GET", "/organizations", OTHER), res.mock);
         assertNoCorsHeaders(res);
      }

      final Response res = new Response();
      filter(APP, " FALSE ").doFilter(request("GET", "/organizations", OTHER), res.mock);
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(OTHER);
   }

   @Test
   public void publicPathsAnswerAnyOriginWithoutCredentials() throws Exception {
      for (final String path : new String[] { "/p/organizations/5c5b6a73b9437f682e35d3b6/projects/5c5b6a73b9437f682e35d3b7", "/templates/code" }) {
         for (final String origin : new String[] { OTHER, "null" }) {
            final Response res = new Response();

            final FilterResult result = filter(APP, "true").doFilter(request("GET", path, origin), res.mock);

            assertThat(result).isEqualTo(FilterResult.CONTINUE);
            assertThat(res.headers(ALLOW_ORIGIN)).containsExactly("*");
            assertThat(res.headers(ALLOW_CREDENTIALS)).isEmpty();
            assertThat(res.headers("Vary")).containsExactly("Origin");
         }
      }
   }

   @Test
   public void publicPathsAnswerAnyOriginEvenWithEmptyList() throws Exception {
      final Response res = new Response();

      filter(null, null).doFilter(request("GET", "/p/organizations/a/projects/b", OTHER), res.mock);

      assertThat(res.headers(ALLOW_ORIGIN)).containsExactly("*");
      assertThat(res.headers(ALLOW_CREDENTIALS)).isEmpty();
   }

   @Test
   public void requestWithoutOriginIsProcessedWithoutCorsHeaders() throws Exception {
      for (final String path : new String[] { "/organizations", "/p/organizations/a/projects/b", "/auth/refresh" }) {
         for (final String enforce : new String[] { "true", "false" }) {
            final Response res = new Response();

            final FilterResult result = filter(APP, enforce).doFilter(request("GET", path, null), res.mock);

            assertThat(result).isEqualTo(FilterResult.CONTINUE);
            assertNoCorsHeaders(res);
            assertThat(res.all.values().stream().flatMap(List::stream).collect(Collectors.toList())).doesNotContainNull().doesNotContain("null");
            assertThat(res.header("X-Frame-Options")).isEqualTo("DENY");
         }
      }
      assertThat(logLines.stream().filter(line -> line.contains("would be refused")).collect(Collectors.toList())).isEmpty();
   }

   @Test
   public void emptyOriginIsTreatedAsMissing() throws Exception {
      final Response res = new Response();

      filter(APP, "false").doFilter(request("GET", "/organizations", ""), res.mock);

      assertNoCorsHeaders(res);
   }

   @Test
   public void nullOriginIsNeverAllowListed() throws Exception {
      final Response res = new Response();

      filter("null," + APP, "true").doFilter(request("GET", "/organizations", "null"), res.mock);

      assertNoCorsHeaders(res);
   }

   @Test
   public void preflightFromAllowListedOriginEchoesAllRequestedHeaders() throws Exception {
      final Response res = new Response();

      final FilterResult result = filter(APP, "true").doFilter(preflight("/organizations", APP, FIVE_HEADERS), res.mock);

      assertThat(result).isEqualTo(FilterResult.BREAK);
      verify(res.mock).setStatus(HttpServletResponse.SC_NO_CONTENT);
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
      assertThat(res.header(ALLOW_HEADERS)).isEqualTo(FIVE_HEADERS);
      assertThat(res.header(ALLOW_METHODS)).isEqualTo("GET, POST, PUT, DELETE, PATCH");
      assertThat(Integer.parseInt(res.header(MAX_AGE))).isPositive();
      assertThat(res.headers("Vary")).containsExactly("Origin");
   }

   @Test
   public void preflightFromUnlistedOriginIsAnsweredWithoutCorsHeadersWhenEnforced() throws Exception {
      final Response res = new Response();

      final FilterResult result = filter(APP, "true").doFilter(preflight("/organizations", OTHER, FIVE_HEADERS), res.mock);

      assertThat(result).isEqualTo(FilterResult.BREAK);
      assertNoCorsHeaders(res);
      assertThat(res.headers("Vary")).containsExactly("Origin");
   }

   @Test
   public void optionsRequestThatIsNotPreflightContinues() throws Exception {
      final Response res = new Response();

      // no Access-Control-Request-Method
      final FilterResult result = filter(APP, "true").doFilter(request("OPTIONS", "/organizations", APP), res.mock);

      assertThat(result).isEqualTo(FilterResult.CONTINUE);
      verify(res.mock, never()).setStatus(anyInt());
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.headers(MAX_AGE)).isEmpty();
   }

   @Test
   public void similarOriginsAreRefused() throws Exception {
      final String[] origins = {
            "http://app.example.com", // scheme
            "https://app.example.com:8443", // port
            "https://app.example.com:443", // explicit default port is not what a browser sends
            "https://app.example.com.evil.test", // suffix
            "https://evil-app.example.com", // prefix
            "https://sub.app.example.com", // subdomain
            "https://app.example.com/", // not an origin
            "https://app.example.com/path", // path
            "https://APP.example.com", // browsers always send lower case
            "https://app.example.com https://evil.test", // list
            "https://app.example.com,https://evil.test",
            "*"
      };

      for (final String origin : origins) {
         final Response res = new Response();

         filter(APP, "true").doFilter(request("GET", "/organizations", origin), res.mock);

         assertThat(res.all.keySet()).as(origin).doesNotContain(ALLOW_ORIGIN, ALLOW_CREDENTIALS);
      }
   }

   @Test
   public void preflightToPublicPathsEchoesHeadersForAnyOriginWithoutCredentials() throws Exception {
      for (final String path : new String[] { "/p/organizations/a/projects/b/views", "/templates/code" }) {
         for (final String origin : new String[] { OTHER, "null" }) {
            final Response res = new Response();

            final FilterResult result = filter(APP, "true").doFilter(preflight(path, origin, FIVE_HEADERS), res.mock);

            assertThat(result).isEqualTo(FilterResult.BREAK);
            assertThat(res.headers(ALLOW_ORIGIN)).containsExactly("*");
            assertThat(res.header(ALLOW_HEADERS)).isEqualTo(FIVE_HEADERS);
            assertThat(res.headers(ALLOW_CREDENTIALS)).isEmpty();
            assertThat(Integer.parseInt(res.header(MAX_AGE))).isPositive();
         }
      }
   }

   @Test
   public void publicPathsEchoAllowListedOriginWithCredentials() throws Exception {
      for (final String path : new String[] { "/templates/code", "/p/organizations/a/projects/b" }) {
         final Response res = new Response();

         filter(APP, "true").doFilter(request("GET", path, APP), res.mock);

         assertThat(res.headers(ALLOW_ORIGIN)).containsExactly(APP);
         assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
      }
   }

   @Test
   public void reportOnlyModeServesPublicPathsToUnlistedOriginAsBefore() throws Exception {
      for (final String path : new String[] { "/templates/code", "/p/organizations/a/projects/b" }) {
         final Response res = new Response();

         final FilterResult result = filter(APP, "false").doFilter(request("GET", path, OTHER), res.mock);

         assertThat(result).isEqualTo(FilterResult.CONTINUE);
         assertThat(res.headers(ALLOW_ORIGIN)).containsExactly(OTHER);
         assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");
      }
   }

   @Test
   public void authEndpointsAreNeverReportOnly() throws Exception {
      for (final String path : new String[] { "/auth/refresh", "/auth/exchange-code", "/auth" }) {
         final HeadersFilter filter = filter(APP, "false");

         final Response res = new Response();
         assertThat(filter.doFilter(request("POST", path, OTHER), res.mock)).isEqualTo(FilterResult.CONTINUE);
         assertNoCorsHeaders(res);

         final Response preflightRes = new Response();
         assertThat(filter.doFilter(preflight(path, OTHER, FIVE_HEADERS), preflightRes.mock)).isEqualTo(FilterResult.BREAK);
         assertNoCorsHeaders(preflightRes);

         final Response nullOrigin = new Response();
         filter.doFilter(request("POST", path, "null"), nullOrigin.mock);
         assertNoCorsHeaders(nullOrigin);
      }
   }

   @Test
   public void originRefusedOnAuthEndpointsIsLoggedOncePerNodeInBothModes() throws Exception {
      for (final String enforce : new String[] { "true", "false" }) {
         logLines.clear();
         final AuthSettings node = new AuthSettings(configuration(APP, enforce));

         filter(node).doFilter(preflight("/auth/refresh", OTHER, FIVE_HEADERS), new Response().mock);
         filter(node).doFilter(request("POST", "/auth/refresh", OTHER), new Response().mock);
         // another session on the same node
         filter(node).doFilter(request("POST", "/auth/exchange-code", OTHER), new Response().mock);
         // the allow-listed origin is served
         filter(node).doFilter(request("POST", "/auth/refresh", APP), new Response().mock);

         assertThat(logLines.stream().filter(line -> line.contains("refused on the auth endpoints")).collect(Collectors.toList())).as(enforce)
               .containsExactly("CORS: origin '" + OTHER + "' is not in cors_allowed_origins and is refused on the auth endpoints.");
      }
   }

   @Test
   public void authEndpointsServeAllowListedOrigin() throws Exception {
      final HeadersFilter filter = filter(APP, "true");

      final Response res = new Response();
      filter.doFilter(request("POST", "/auth/refresh", APP), res.mock);
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.header(ALLOW_CREDENTIALS)).isEqualTo("true");

      final Response preflightRes = new Response();
      assertThat(filter.doFilter(preflight("/auth/refresh", APP, FIVE_HEADERS), preflightRes.mock)).isEqualTo(FilterResult.BREAK);
      assertThat(preflightRes.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(preflightRes.header(ALLOW_HEADERS)).isEqualTo(FIVE_HEADERS);
   }

   @Test
   public void pathsOnlyResemblingAuthOrPublicOnesAreOrdinary() throws Exception {
      // report-only applies, it is not an auth endpoint
      final Response authLike = new Response();
      filter(APP, "false").doFilter(request("GET", "/authors", OTHER), authLike.mock);
      assertThat(authLike.header(ALLOW_ORIGIN)).isEqualTo(OTHER);

      for (final String path : new String[] { "/projects/p/1", "/templatesx/1", "/pusher", null }) {
         final Response res = new Response();
         filter(APP, "true").doFilter(request("GET", path, OTHER), res.mock);
         assertNoCorsHeaders(res);
      }
   }

   @Test
   public void effectiveModeAndListAreLoggedOncePerNode() throws Exception {
      final AuthSettings node = new AuthSettings(configuration(APP + ", http://localhost:7000", "false"));

      // two sessions on the same node
      filter(node).doFilter(request("GET", "/organizations", null), new Response().mock);
      filter(node).doFilter(request("GET", "/organizations", null), new Response().mock);

      final List<String> startLines = logLines.stream().filter(line -> line.startsWith("CORS allow-list")).collect(Collectors.toList());
      assertThat(startLines).hasSize(1);
      assertThat(startLines.get(0)).contains("report-only").contains(APP).contains("http://localhost:7000");
   }

   @Test
   public void configurationIsReadOncePerNode() throws Exception {
      final DefaultConfigurationProducer configurationProducer = configuration(APP, "true");

      final AuthSettings node = new AuthSettings(configurationProducer);

      filter(node).doFilter(request("GET", "/organizations", APP), new Response().mock);
      filter(node).doFilter(request("GET", "/organizations", APP), new Response().mock);

      verify(configurationProducer).get("cors_allowed_origins");
      verify(configurationProducer).get("cors_enforce");
   }

   @Test
   public void unauthorizedResponseKeepsCorsHeadersOfAllowListedOrigin() throws Exception {
      final Response res = new Response();
      final FilterChain chain = mock(FilterChain.class);

      // no bearer token
      auth0Filter(filter(APP, "true")).doFilter(request("GET", "/organizations", APP), res.mock, chain);

      final InOrder order = inOrder(res.mock);
      order.verify(res.mock).addHeader(ALLOW_ORIGIN, APP);
      order.verify(res.mock).addHeader(ALLOW_CREDENTIALS, "true");
      order.verify(res.mock).sendError(HttpServletResponse.SC_UNAUTHORIZED);
      verify(res.mock, never()).reset();
      verify(chain, never()).doFilter(any(), any());
   }

   @Test
   public void preflightIsAnsweredBeforeAuthentication() throws Exception {
      final Response res = new Response();
      final FilterChain chain = mock(FilterChain.class);

      auth0Filter(filter(APP, "true")).doFilter(preflight("/organizations", APP, FIVE_HEADERS), res.mock, chain);

      verify(res.mock).setStatus(HttpServletResponse.SC_NO_CONTENT);
      verify(res.mock, never()).sendError(anyInt());
      verify(res.mock, never()).sendError(anyInt(), anyString());
      verify(chain, never()).doFilter(any(), any());
      assertThat(res.header(ALLOW_ORIGIN)).isEqualTo(APP);
      assertThat(res.header(ALLOW_HEADERS)).isEqualTo(FIVE_HEADERS);
   }

   private void assertNoCorsHeaders(final Response res) {
      assertThat(res.all.keySet()).noneMatch(name -> name.startsWith("Access-Control-"));
   }

   private HeadersFilter filter(final String allowedOrigins, final String enforce) throws Exception {
      return filter(new AuthSettings(configuration(allowedOrigins, enforce)));
   }

   // the settings stand for one node, each filter for one session on it
   private HeadersFilter filter(final AuthSettings authSettings) throws Exception {
      final HeadersFilter filter = new HeadersFilter();
      set(filter, "authSettings", authSettings);
      set(filter, "requestDataKeeper", new RequestDataKeeper());
      set(filter, "permissionsChecker", mock(PermissionsChecker.class));
      return filter;
   }

   // the policy is read from the property file only, never from the configuration users store in the database
   private DefaultConfigurationProducer configuration(final String allowedOrigins, final String enforce) {
      final DefaultConfigurationProducer configurationProducer = mock(DefaultConfigurationProducer.class);
      when(configurationProducer.get("cors_allowed_origins")).thenReturn(allowedOrigins);
      when(configurationProducer.get("cors_enforce")).thenReturn(enforce);
      return configurationProducer;
   }

   private Auth0Filter auth0Filter(final HeadersFilter headersFilter) throws Exception {
      final Auth0Filter filter = new Auth0Filter();
      set(filter, "log", Logger.getLogger(HeadersFilterTest.class.getName()));
      set(filter, "authenticatedUser", mock(AuthenticatedUser.class));
      set(filter, "sentryFacade", mock(SentryFacade.class));
      final AllowedHostsFilter allowedHostsFilter = mock(AllowedHostsFilter.class);
      when(allowedHostsFilter.doFilter(any(), any())).thenReturn(FilterResult.CONTINUE);
      set(filter, "allowedHostsFilter", allowedHostsFilter);
      set(filter, "headersFilter", headersFilter);
      set(filter, "optionsResendVerificationEmailFilter", new OptionsResendVerificationEmailFilter());
      set(filter, "resendVerificationEmailFilter", mock(ResendVerificationEmailFilter.class));
      set(filter, "publicViewFilter", new PublicViewFilter());
      set(filter, "requestDataKeeper", new RequestDataKeeper());
      set(filter, "requestSigner", mock(RequestSigner.class));
      set(filter, "userAuth0Utils", mock(UserAuth0Utils.class));
      set(filter, "skipSecurity", false);
      final FilterConfig filterConfig = mock(FilterConfig.class);
      when(filterConfig.getServletContext()).thenReturn(mock(ServletContext.class));
      set(filter, "filterConfig", filterConfig);
      return filter;
   }

   private HttpServletRequest request(final String method, final String path, final String origin) {
      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getMethod()).thenReturn(method);
      when(req.getPathInfo()).thenReturn(path);
      when(req.getRequestURI()).thenReturn("/lumeer-engine/rest" + path);
      when(req.getHeader("Origin")).thenReturn(origin);
      return req;
   }

   private HttpServletRequest preflight(final String path, final String origin, final String requestHeaders) {
      final HttpServletRequest req = request("OPTIONS", path, origin);
      when(req.getHeader("Access-Control-Request-Method")).thenReturn("POST");
      when(req.getHeader("Access-Control-Request-Headers")).thenReturn(requestHeaders);
      return req;
   }

   private static void set(final Object target, final String name, final Object value) throws Exception {
      final Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
   }

   /**
    * A response remembering the headers it was given.
    */
   private static class Response {

      private final Map<String, List<String>> all = new LinkedHashMap<>();
      private final HttpServletResponse mock = mock(HttpServletResponse.class);

      private Response() {
         doAnswer(invocation -> {
            all.computeIfAbsent(invocation.getArgument(0), name -> new ArrayList<>()).add(invocation.getArgument(1));
            return null;
         }).when(mock).addHeader(any(), any());
         doAnswer(invocation -> {
            final List<String> values = new ArrayList<>();
            values.add(invocation.getArgument(1));
            all.put(invocation.getArgument(0), values);
            return null;
         }).when(mock).setHeader(any(), any());
      }

      private List<String> headers(final String name) {
         return all.getOrDefault(name, List.of());
      }

      private String header(final String name) {
         final List<String> values = headers(name);
         assertThat(values).as(name).hasSize(1);
         return values.get(0);
      }
   }
}
