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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.User;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.storage.api.dao.UserDao;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Signed URLs are honored and issued for the project content download only.
 */
public class RequestSignerTest {

   private static final String USER_ID = "5f0000000000000000000001";
   private static final String DOWNLOAD_PATH = "/organizations/5f00000000000000000000a1/projects/5f00000000000000000000b2/raw/download";

   private RequestSigner signer;
   private User user;

   @BeforeEach
   public void setUp() throws Exception {
      final DefaultConfigurationProducer configurationProducer = mock(DefaultConfigurationProducer.class);
      when(configurationProducer.get(DefaultConfigurationProducer.SIGNING_SECRET)).thenReturn("test-secret");

      user = new User("signed@lumeer.io");
      user.setId(USER_ID);
      final UserDao userDao = mock(UserDao.class);
      when(userDao.getUserById(USER_ID)).thenReturn(user);

      signer = new RequestSigner();
      set(signer, "configurationProducer", configurationProducer);
      set(signer, "userDao", userDao);
   }

   @Test
   public void downloadPathIsSignedAndVerified() {
      final HttpServletRequest req = signedRequest("GET", DOWNLOAD_PATH);

      assertThat(signer.isSigned(req)).isTrue();
      assertThat(signer.verify(req)).isSameAs(user);
   }

   @Test
   public void otherPathsAreNotSigned() {
      final String project = DOWNLOAD_PATH.substring(0, DOWNLOAD_PATH.length() - "/raw/download".length());

      assertThat(signer.isSigned(requestWithSignature("GET", "/users/current"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", project + "/raw"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", project + "/collections"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", DOWNLOAD_PATH + "/more"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", DOWNLOAD_PATH + "/"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", DOWNLOAD_PATH + ";x=1"))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", "/prefix" + DOWNLOAD_PATH))).isFalse();
      assertThat(signer.isSigned(requestWithSignature("GET", "/organizations/5f00000000000000000000a1/projects/not-an-id/raw/download"))).isFalse();
   }

   @Test
   public void otherMethodsAreNotSigned() {
      assertThat(signer.isSigned(requestWithSignature("POST", DOWNLOAD_PATH))).isFalse();
   }

   @Test
   public void otherPathsCannotBeSigned() {
      assertThatThrownBy(() -> signer.sign("/users/current", USER_ID, Instant.now().plusSeconds(60)))
            .isInstanceOf(IllegalArgumentException.class);
   }

   private HttpServletRequest signedRequest(final String method, final String path) {
      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getMethod()).thenReturn(method);
      when(req.getPathInfo()).thenReturn(path);
      for (final String param : signer.sign(path, USER_ID, Instant.now().plusSeconds(60)).split("&")) {
         final String[] parts = param.split("=", 2);
         when(req.getParameter(parts[0])).thenReturn(parts[1]);
      }
      return req;
   }

   private static HttpServletRequest requestWithSignature(final String method, final String path) {
      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getMethod()).thenReturn(method);
      when(req.getPathInfo()).thenReturn(path);
      when(req.getParameter(RequestSigner.USER_PARAM)).thenReturn(USER_ID);
      when(req.getParameter(RequestSigner.EXPIRES_PARAM)).thenReturn(String.valueOf(Instant.now().plusSeconds(60).getEpochSecond()));
      when(req.getParameter(RequestSigner.SIGNATURE_PARAM)).thenReturn("anything");
      return req;
   }

   private static void set(final Object target, final String name, final Object value) throws Exception {
      final Field field = RequestSigner.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
   }
}
