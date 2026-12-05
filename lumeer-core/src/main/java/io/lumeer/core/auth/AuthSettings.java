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

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The security settings of the browser access that are the same for all requests and sessions of the node:
 * the CORS allow-list, the cookie of the login session and the accepted audiences of access tokens. Built once, when first needed.
 */
@ApplicationScoped
public class AuthSettings {

   // read straight from the property file, the values stored in the database by users must never change the security settings
   @Inject
   private DefaultConfigurationProducer configurationProducer;

   private CorsPolicy corsPolicy;
   private RefreshCookie refreshCookie;
   private TokenAudiences tokenAudiences;
   private final AtomicBoolean missingKeyReported = new AtomicBoolean(false);

   public AuthSettings() {
   }

   /**
    * Creates the settings out of the container.
    */
   public AuthSettings(final DefaultConfigurationProducer configurationProducer) {
      this.configurationProducer = configurationProducer;
      init();
   }

   @PostConstruct
   void init() {
      corsPolicy = CorsPolicy.fromConfiguration(
            Optional.ofNullable(configurationProducer.get(CorsPolicy.ALLOWED_ORIGINS_KEY)),
            Optional.ofNullable(configurationProducer.get(CorsPolicy.ENFORCE_KEY)));
      refreshCookie = RefreshCookie.fromConfiguration(configurationProducer);
      tokenAudiences = TokenAudiences.fromConfiguration(Optional.ofNullable(configurationProducer.get(TokenAudiences.AUDIENCES_KEY)));
   }

   /**
    * @return the policy deciding which origins are served.
    */
   public CorsPolicy getCorsPolicy() {
      return corsPolicy;
   }

   /**
    * @return the cookie keeping the login session of a browser.
    */
   public RefreshCookie getRefreshCookie() {
      return refreshCookie;
   }

   /**
    * @return the audiences an access token must be issued for.
    */
   public TokenAudiences getTokenAudiences() {
      return tokenAudiences;
   }

   /**
    * @return true for the first caller that found the signing key of the cookie missing, false for all the others:
    *       the missing key is to be reported once per node.
    */
   public boolean reportMissingKey() {
      return missingKeyReported.compareAndSet(false, true);
   }
}
