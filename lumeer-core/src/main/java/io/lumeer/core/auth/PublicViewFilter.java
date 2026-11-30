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

import java.io.IOException;
import java.io.Serializable;
import jakarta.enterprise.context.SessionScoped;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@SessionScoped
public class PublicViewFilter implements AuthFilter, Serializable {
   @Override
   public void init(final FilterConfig filterConfig) throws ServletException {

   }

   @Override
   public FilterResult doFilter(final HttpServletRequest req, final HttpServletResponse res) throws IOException, ServletException {
      if (isPublicView(req)) {
         return FilterResult.NEXT;
      }

      return FilterResult.CONTINUE;
   }

   /**
    * Checks whether the request goes to the routes with the content of public projects. These are served without any login.
    *
    * @param req the request to check.
    * @return whether the request goes to the routes with the content of public projects.
    */
   public static boolean isPublicView(final HttpServletRequest req) {
      return req.getPathInfo() != null && req.getPathInfo().startsWith("/p/");
   }
}
