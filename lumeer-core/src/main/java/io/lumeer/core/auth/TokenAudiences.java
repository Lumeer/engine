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

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The audiences an access token must be issued for to be accepted by this engine.
 *
 * The identity provider signs the tokens of all its applications with the same key, the audience tells which
 * API a token was issued for. The user interface asks for a token for its own address followed by a slash,
 * the login with a password ({@code POST rest/users/login}) for the address of the engine with its context path.
 * A token is accepted when at least one of its audiences is on the list ({@link #AUDIENCES_KEY}), compared exactly.
 * With no list, the audience is not checked and that is logged when the node starts.
 */
public class TokenAudiences {

   /** comma-separated list of the accepted audiences, missing or empty means that the audience is not checked */
   public static final String AUDIENCES_KEY = "auth_audiences";

   private static final Logger log = Logger.getLogger(TokenAudiences.class.getName());

   private final Set<String> audiences;

   /**
    * @param audiencesConfig
    *       comma-separated list of audiences, null or empty for no check.
    */
   public TokenAudiences(final String audiencesConfig) {
      final Set<String> parsed = new LinkedHashSet<>();
      if (audiencesConfig != null) {
         Arrays.stream(audiencesConfig.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(parsed::add);
      }
      this.audiences = Collections.unmodifiableSet(parsed);
   }

   /**
    * Creates the list from the configured value and logs what is checked.
    */
   public static TokenAudiences fromConfiguration(final Optional<String> audiencesConfig) {
      final TokenAudiences tokenAudiences = new TokenAudiences(audiencesConfig.orElse(null));
      if (tokenAudiences.isChecked()) {
         log.info(String.format("Access tokens are accepted for the audiences: %s", tokenAudiences.audiences));
      } else {
         log.warning(String.format("The audience of access tokens is not checked, %s is not set.", AUDIENCES_KEY));
      }
      return tokenAudiences;
   }

   /**
    * @return true when a list is configured and tokens for other audiences are refused.
    */
   public boolean isChecked() {
      return !audiences.isEmpty();
   }

   public Set<String> getAudiences() {
      return audiences;
   }

   /**
    * @param tokenAudiences
    *       the audiences of a token, null when it has none.
    * @return true when the token may be used with this engine.
    */
   public boolean accepts(final Collection<String> tokenAudiences) {
      if (!isChecked()) {
         return true;
      }
      return tokenAudiences != null && tokenAudiences.stream().anyMatch(audiences::contains);
   }
}
