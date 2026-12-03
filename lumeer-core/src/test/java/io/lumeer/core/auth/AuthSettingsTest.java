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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * The settings shared by all requests and sessions of a node are read and announced once.
 */
public class AuthSettingsTest {

   private static final String APP = "https://app.example.com";
   private static final String KEY = "unit-test-signing-key-0123456789";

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
   public void policyAndCookieAreBuiltOnceFromTheConfiguration() {
      final DefaultConfigurationProducer configuration = configuration(APP, "false", KEY);

      final AuthSettings settings = new AuthSettings(configuration);

      final CorsPolicy policy = settings.getCorsPolicy();
      assertThat(policy.getAllowedOrigins()).containsExactly(APP);
      assertThat(policy.isEnforced()).isFalse();
      assertThat(settings.getCorsPolicy()).isSameAs(policy);

      final RefreshCookie cookie = settings.getRefreshCookie();
      assertThat(cookie.isConfigured()).isTrue();
      assertThat(cookie.getName()).isEqualTo("lumeer_test");
      assertThat(settings.getRefreshCookie()).isSameAs(cookie);

      verify(configuration).get(CorsPolicy.ALLOWED_ORIGINS_KEY);
      verify(configuration).get(CorsPolicy.ENFORCE_KEY);
      verify(configuration).get(DefaultConfigurationProducer.SIGNING_SECRET);
   }

   @Test
   public void effectiveModeAndListAreLoggedOnce() {
      final AuthSettings settings = new AuthSettings(configuration(APP, "true", KEY));

      settings.getCorsPolicy();
      settings.getCorsPolicy();
      settings.getRefreshCookie();

      final List<String> startLines = logLines.stream().filter(line -> line.startsWith("CORS allow-list")).collect(Collectors.toList());
      assertThat(startLines).hasSize(1);
      assertThat(startLines.get(0)).contains("enforce").contains(APP);
   }

   @Test
   public void missingValuesGiveTheSecureDefaults() {
      final AuthSettings settings = new AuthSettings(mock(DefaultConfigurationProducer.class));

      assertThat(settings.getCorsPolicy().isEnforced()).isTrue();
      assertThat(settings.getCorsPolicy().getAllowedOrigins()).isEmpty();
      assertThat(settings.getRefreshCookie().isConfigured()).isFalse();
   }

   @Test
   public void missingKeyIsToBeReportedOncePerNode() {
      final AuthSettings settings = new AuthSettings(configuration(APP, "true", null));

      assertThat(settings.reportMissingKey()).isTrue();
      assertThat(settings.reportMissingKey()).isFalse();
      assertThat(settings.reportMissingKey()).isFalse();

      // another node
      assertThat(new AuthSettings(configuration(APP, "true", null)).reportMissingKey()).isTrue();
   }

   @Test
   public void containerCanCreateAndProxyTheBean() throws Exception {
      assertThat(AuthSettings.class.isAnnotationPresent(ApplicationScoped.class)).isTrue();
      assertThat(Modifier.isFinal(AuthSettings.class.getModifiers())).isFalse();
      assertThat(Modifier.isPublic(AuthSettings.class.getConstructor().getModifiers())).isTrue();

      // what the container does: an empty instance, the injection, the callback
      final AuthSettings settings = new AuthSettings();
      final Field field = AuthSettings.class.getDeclaredField("configurationProducer");
      field.setAccessible(true);
      field.set(settings, configuration(APP, "true", KEY));
      settings.init();

      assertThat(settings.getCorsPolicy().isAllowedOrigin(APP)).isTrue();
      assertThat(settings.getRefreshCookie().isConfigured()).isTrue();
   }

   private DefaultConfigurationProducer configuration(final String allowedOrigins, final String enforce, final String key) {
      final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get(CorsPolicy.ALLOWED_ORIGINS_KEY)).thenReturn(allowedOrigins);
      when(configuration.get(CorsPolicy.ENFORCE_KEY)).thenReturn(enforce);
      when(configuration.get(DefaultConfigurationProducer.SIGNING_SECRET)).thenReturn(key);
      when(configuration.get(RefreshCookie.NAME_KEY)).thenReturn("lumeer_test");
      return configuration;
   }
}
