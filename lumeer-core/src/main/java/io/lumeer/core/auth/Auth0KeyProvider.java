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

import com.auth0.jwt.interfaces.RSAKeyProvider;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The signing keys of the identity provider, by their key id.
 *
 * A token is checked with the key its header names, never with another one. The keys are read when the first
 * token comes and again when a token names a key that is not known: the identity provider publishes a new key
 * before it starts to sign with it. A token can name any key id, so the keys are read at most once in
 * {@link #RELOAD_PERIOD_MILLIS}, no matter how many unknown ids come.
 */
public class Auth0KeyProvider implements RSAKeyProvider {

   /** the shortest time between two readings of the keys */
   static final long RELOAD_PERIOD_MILLIS = 60_000;

   private static final Logger log = Logger.getLogger(Auth0KeyProvider.class.getName());

   private final Callable<Map<String, RSAPublicKey>> loader;
   private final LongSupplier clock;

   private volatile Map<String, RSAPublicKey> keys = Collections.emptyMap();
   private boolean loadedOnce = false;
   private long lastLoad = 0;

   /**
    * @param loader
    *       reads the published keys of the identity provider, by their key id.
    */
   public Auth0KeyProvider(final Callable<Map<String, RSAPublicKey>> loader) {
      this(loader, System::currentTimeMillis);
   }

   Auth0KeyProvider(final Callable<Map<String, RSAPublicKey>> loader, final LongSupplier clock) {
      this.loader = loader;
      this.clock = clock;
   }

   /**
    * @return the key of the given id, null when the identity provider has no such key: the token is refused then.
    */
   @Override
   public RSAPublicKey getPublicKeyById(final String keyId) {
      if (keyId == null) {
         return null;
      }

      final RSAPublicKey key = keys.get(keyId);
      return key != null ? key : reloadAndGet(keyId);
   }

   private synchronized RSAPublicKey reloadAndGet(final String keyId) {
      // another thread could read the keys while this one waited
      final RSAPublicKey key = keys.get(keyId);
      if (key != null) {
         return key;
      }

      final long now = clock.getAsLong();
      if (loadedOnce && now - lastLoad < RELOAD_PERIOD_MILLIS) {
         return null;
      }
      loadedOnce = true;
      lastLoad = now;

      try {
         final Map<String, RSAPublicKey> loaded = loader.call();
         if (loaded == null || loaded.isEmpty()) {
            log.warning("The identity provider published no usable signing key, keeping the keys known so far.");
         } else {
            keys = Map.copyOf(loaded);
         }
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to read the signing keys of the identity provider, keeping the keys known so far.", e);
      }

      return keys.get(keyId);
   }

   @Override
   public RSAPrivateKey getPrivateKey() {
      return null; // tokens are only verified here
   }

   @Override
   public String getPrivateKeyId() {
      return null;
   }
}
