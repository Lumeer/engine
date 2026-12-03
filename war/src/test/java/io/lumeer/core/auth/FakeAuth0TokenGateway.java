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

import com.auth0.exception.Auth0Exception;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;

/**
 * Stands in for Auth0 in the deployed test archive, so that no integration test ever reaches Auth0.
 * As an alternative with a priority it replaces {@link SdkAuth0TokenGateway} for the whole archive.
 * Answers the calls with the prepared tokens or failures in their order, a revocation succeeds unless a failure is prepared.
 */
@Alternative
@Priority(1)
@ApplicationScoped
public class FakeAuth0TokenGateway implements Auth0TokenGateway {

   private final List<String> calls = new ArrayList<>();
   private final Deque<Object> answers = new ArrayDeque<>();

   public synchronized void reset() {
      calls.clear();
      answers.clear();
   }

   public synchronized void willAnswer(final String accessToken, final String refreshToken, final long expiresIn) {
      answers.add(new Tokens(accessToken, refreshToken, "Bearer", expiresIn));
   }

   public synchronized void willFail(final Auth0Exception failure) {
      answers.add(failure);
   }

   /**
    * @return the calls made so far, as operation:argument[:argument].
    */
   public synchronized List<String> getCalls() {
      return new ArrayList<>(calls);
   }

   @Override
   public synchronized Tokens exchangeCode(final String code, final String codeVerifier) throws Auth0Exception {
      calls.add("exchange:" + code + ":" + codeVerifier);
      return next();
   }

   @Override
   public synchronized Tokens refreshToken(final String refreshToken) throws Auth0Exception {
      calls.add("refresh:" + refreshToken);
      return next();
   }

   @Override
   public synchronized void revokeToken(final String refreshToken) throws Auth0Exception {
      calls.add("revoke:" + refreshToken);
      if (answers.peek() instanceof Auth0Exception) {
         next();
      }
   }

   private Tokens next() throws Auth0Exception {
      final Object answer = answers.poll();
      if (answer instanceof Auth0Exception) {
         throw (Auth0Exception) answer;
      }
      if (answer == null) {
         throw new Auth0Exception("No answer prepared");
      }
      return (Tokens) answer;
   }
}
