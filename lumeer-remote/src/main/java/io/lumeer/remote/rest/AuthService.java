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

import io.lumeer.core.auth.AuthCsrfCheck;
import io.lumeer.core.facade.AuthFacade;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The login session of a browser, see {@link AuthFacade} for the contract of the endpoints.
 */
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Path("auth")
public class AuthService extends AbstractService {

   /** optional request header with the build of the user interface, used only in the log of auth events */
   public static final String UI_BUILD_HEADER = "X-Lumeer-Build";

   @Inject
   private AuthFacade authFacade;

   @Inject
   private HttpServletRequest servletRequest;

   @POST
   @Path("exchange-code")
   public Response exchangeCode(@QueryParam("code") final String code, final String body) {
      return response(authFacade.exchangeCode(call(), code, body));
   }

   @POST
   @Path("refresh")
   public Response refreshToken(@QueryParam("token") final String token) {
      return response(authFacade.refresh(call(), token));
   }

   @POST
   @Path("session-type")
   public Response sessionType(final String body) {
      return response(authFacade.sessionType(call(), body));
   }

   @POST
   @Path("logout")
   public Response logout() {
      return response(authFacade.logout(call()));
   }

   @POST
   @Path("revoke-legacy")
   public Response revokeLegacy(final String body) {
      return response(authFacade.revokeLegacy(call(), body));
   }

   private AuthFacade.Call call() {
      return new AuthFacade.Call(
            servletRequest.getHeader(AuthCsrfCheck.HEADER),
            servletRequest.getHeader(AuthCsrfCheck.ORIGIN_HEADER),
            servletRequest.getHeader(AuthCsrfCheck.FETCH_SITE_HEADER),
            servletRequest.getHeader(UI_BUILD_HEADER),
            this::cookie);
   }

   private String cookie(final String name) {
      final Cookie[] cookies = servletRequest.getCookies();
      if (cookies != null) {
         for (final Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
               return cookie.getValue();
            }
         }
      }
      return null;
   }

   private Response response(final AuthFacade.Answer answer) {
      if (answer.isInvalidateSession()) {
         final HttpSession session = servletRequest.getSession(false);
         if (session != null) {
            session.invalidate();
         }
      }

      final Response.ResponseBuilder builder = Response.status(answer.getStatus());
      if (answer.getEntity() != null) {
         builder.entity(answer.getEntity()).type(answer.getEntity() instanceof String ? MediaType.TEXT_PLAIN : MediaType.APPLICATION_JSON);
      }
      if (answer.getSetCookie() != null) {
         // written by hand, the cookie API of JAX-RS has no SameSite
         builder.header("Set-Cookie", answer.getSetCookie());
      }

      // no token may stay in any cache
      return builder.header("Cache-Control", "no-store").header("Pragma", "no-cache").build();
   }
}
