// Copyright © Microsoft Corporation
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package org.opengroup.osdu.workflow.provider.azure.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.azure.spring.cloud.autoconfigure.implementation.aad.filter.UserPrincipal;
import com.nimbusds.jwt.JWTClaimsSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opengroup.osdu.core.common.entitlements.AuthorizationServiceImpl;
import org.opengroup.osdu.core.common.entitlements.IEntitlementsFactory;
import org.opengroup.osdu.core.common.entitlements.IEntitlementsService;
import org.opengroup.osdu.core.common.http.HttpResponse;
import org.opengroup.osdu.core.common.logging.JaxRsDpsLog;
import org.opengroup.osdu.core.common.model.entitlements.AuthorizationResponse;
import org.opengroup.osdu.core.common.model.entitlements.EntitlementsException;
import org.opengroup.osdu.core.common.model.entitlements.GroupInfo;
import org.opengroup.osdu.core.common.model.entitlements.Groups;
import org.opengroup.osdu.core.common.model.http.AppException;
import org.opengroup.osdu.core.common.model.http.DpsHeaders;
import org.opengroup.osdu.core.common.provider.interfaces.IAuthorizationService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class AdminAuthorizationServiceImplTest {
  private static final String GROUP = "service.workflow.system-admin";
  private static final String PARTITION = "opendes";
  private static final String USER = "caller-id";
  private static final String OID = "11111111-2222-3333-4444-555555555555";
  private static final String APP = "66666666-7777-8888-9999-000000000000";

  @Mock
  private IEntitlementsFactory entitlementsFactory;

  @Mock
  private IEntitlementsService entitlementsService;

  @Mock
  private IAuthorizationService allowing;

  // The library's own service, so its status codes are the ones under test.
  private final IAuthorizationService authorizationService = new AuthorizationServiceImpl();

  private final DpsHeaders headers = new DpsHeaders();

  private final List<String> warnings = new CopyOnWriteArrayList<>();
  private final AbstractAppender capture =
      new AbstractAppender("capture", null, null, true, Property.EMPTY_ARRAY) {
        @Override
        public void append(LogEvent event) {
          if (event.getLevel() == Level.WARN) {
            warnings.add(event.getMessage().getFormattedMessage());
          }
        }
      };

  @BeforeEach
  void setUp() {
    Configurator.setLevel(AdminAuthorizationServiceImpl.class.getName(), Level.WARN);
    capture.start();
    ((Logger) LogManager.getLogger(AdminAuthorizationServiceImpl.class)).addAppender(capture);
    ReflectionTestUtils.setField(authorizationService, "factory", entitlementsFactory);
    ReflectionTestUtils.setField(authorizationService, "jaxRsDpsLog", mock(JaxRsDpsLog.class));
    headers.put(DpsHeaders.AUTHORIZATION, "Bearer token");
    headers.put(DpsHeaders.USER_EMAIL, "RootUser");
  }

  @AfterEach
  void tearDown() {
    ((Logger) LogManager.getLogger(AdminAuthorizationServiceImpl.class)).removeAppender(capture);
    capture.stop();
    SecurityContextHolder.clearContext();
  }

  @Test
  void memberOfTheGroupIsAllowedAndRecordedAsTheUser() throws Exception {
    callerHolds(USER, "users", GROUP);

    assertTrue(serviceFor(PARTITION).isDomainAdminServiceAccount());
    assertEquals(USER, headers.getUserEmail());
    assertIterableEquals(List.of(), warnings);
  }

  @Test
  void groupIsReadFromTheConfiguredPartitionAndTheRequestKeepsNone() throws Exception {
    callerHolds(USER, GROUP);

    serviceFor(PARTITION).isDomainAdminServiceAccount();

    ArgumentCaptor<DpsHeaders> sent = ArgumentCaptor.forClass(DpsHeaders.class);
    verify(entitlementsFactory).create(sent.capture());
    assertEquals(PARTITION, sent.getValue().getPartitionId());
    assertEquals("Bearer token", sent.getValue().getAuthorization());
    assertNull(headers.getPartitionId());
  }

  @Test
  void groupIsReadForTheCallerNotTheImpersonatedUser() throws Exception {
    headers.put(DpsHeaders.ON_BEHALF_OF, "system-admin-id");
    callerHolds(USER, GROUP);

    serviceFor(PARTITION).isDomainAdminServiceAccount();

    ArgumentCaptor<DpsHeaders> sent = ArgumentCaptor.forClass(DpsHeaders.class);
    verify(entitlementsFactory).create(sent.capture());
    assertNull(sent.getValue().getOnBehalfOf());
    assertEquals("system-admin-id", headers.getOnBehalfOf());
  }

  @ParameterizedTest
  @ValueSource(strings = {"service.workflow.admin", "service.workflow.system-admins", "users.datalake.ops"})
  void callerOutsideTheGroupIsRefused(String held) throws Exception {
    callerHolds(USER, "users", held);

    assertFalse(serviceFor(PARTITION).isDomainAdminServiceAccount());
    assertEquals("RootUser", headers.getUserEmail());
    assertIterableEquals(List.of("Refused system workflow request from oid=unknown app=unknown: "
        + "caller is not in " + GROUP + " in partition " + PARTITION), warnings);
  }

  @Test
  void refusalNamesTheCallerFromTheVerifiedClaims() throws Exception {
    signedInAs(Map.of("oid", OID, "azp", APP));
    entitlementsAnswers(401);

    serviceFor(PARTITION).isDomainAdminServiceAccount();

    assertIterableEquals(List.of("Refused system workflow request from oid=" + OID + " app=" + APP
        + ": caller is not in " + GROUP + " in partition " + PARTITION), warnings);
  }

  @Test
  void refusalNamesTheApplicationFromAV1Token() throws Exception {
    signedInAs(Map.of("oid", OID, "appid", APP));
    entitlementsAnswers(401);

    serviceFor(PARTITION).isDomainAdminServiceAccount();

    assertTrue(warnings.get(0).contains("oid=" + OID + " app=" + APP + ":"), warnings.get(0));
  }

  @Test
  void claimsThatAreNotIdentifiersAreNotLogged() throws Exception {
    signedInAs(Map.of("oid", "x\nRefused nothing", "azp", List.of(APP)));
    entitlementsAnswers(401);

    serviceFor(PARTITION).isDomainAdminServiceAccount();

    assertTrue(warnings.get(0).contains("oid=unknown app=unknown:"), warnings.get(0));
  }

  @Test
  void callerUnknownToEntitlementsIsRefused() throws Exception {
    entitlementsAnswers(401);

    assertFalse(serviceFor(PARTITION).isDomainAdminServiceAccount());
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void unnamedCallerIsRefused(String user) throws Exception {
    callerHolds(user, GROUP);

    assertFalse(serviceFor(PARTITION).isDomainAdminServiceAccount());
    assertIterableEquals(List.of("Refused system workflow request from oid=unknown app=unknown: "
        + "Entitlements returned no user for " + GROUP + " in partition " + PARTITION), warnings);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void unsetPartitionIsRefusedWithoutAskingEntitlements(String partition) {
    assertFalse(serviceFor(partition).isDomainAdminServiceAccount());
    verifyNoInteractions(entitlementsFactory);
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 403, 404, 500, 503})
  void entitlementsErrorKeepsItsStatus(int status) throws Exception {
    entitlementsAnswers(status);
    AdminAuthorizationServiceImpl service = serviceFor(PARTITION);

    AppException thrown = assertThrows(AppException.class, service::isDomainAdminServiceAccount);

    assertEquals(status, thrown.getError().getCode());
  }

  @Test
  void partitionComesFromTheEnvironmentVariableTheStackSets() {
    when(allowing.authorizeAny(any(DpsHeaders.class), eq(GROUP)))
        .thenReturn(AuthorizationResponse.builder().user(USER).build());

    contextRunner(Map.of("AZURE_SYSTEM_AUTHORIZATIONPARTITION", PARTITION))
        .run(context -> assertTrue(
            context.getBean(AdminAuthorizationServiceImpl.class).isDomainAdminServiceAccount()));
  }

  @Test
  void startsAndRefusesWhenTheVariableIsAbsent() {
    contextRunner(Map.of()).run(context -> assertFalse(
        context.getBean(AdminAuthorizationServiceImpl.class).isDomainAdminServiceAccount()));
  }

  private ApplicationContextRunner contextRunner(Map<String, Object> environment) {
    return new ApplicationContextRunner()
        .withInitializer(context -> {
          MutablePropertySources sources = context.getEnvironment().getPropertySources();
          sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
          sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
              new SystemEnvironmentPropertySource(
                  StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        })
        .withBean(DpsHeaders.class, () -> headers)
        .withBean(IAuthorizationService.class, () -> allowing)
        .withBean(AdminAuthorizationServiceImpl.class);
  }

  private AdminAuthorizationServiceImpl serviceFor(String partition) {
    return new AdminAuthorizationServiceImpl(headers, authorizationService, partition);
  }

  private static void signedInAs(Map<String, Object> claims) {
    JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
    claims.forEach(builder::claim);
    SecurityContextHolder.getContext().setAuthentication(new PreAuthenticatedAuthenticationToken(
        new UserPrincipal(null, null, builder.build()), null, List.of()));
  }

  private void callerHolds(String user, String... names) throws Exception {
    Groups groups = new Groups();
    groups.setMemberEmail(user);
    groups.setGroups(Stream.of(names).map(AdminAuthorizationServiceImplTest::group).toList());
    when(entitlementsFactory.create(any())).thenReturn(entitlementsService);
    when(entitlementsService.getGroups()).thenReturn(groups);
  }

  private void entitlementsAnswers(int status) throws Exception {
    HttpResponse response = new HttpResponse();
    response.setResponseCode(status);
    when(entitlementsFactory.create(any())).thenReturn(entitlementsService);
    when(entitlementsService.getGroups()).thenThrow(new EntitlementsException("refused", response));
  }

  private static GroupInfo group(String name) {
    GroupInfo group = new GroupInfo();
    group.setName(name);
    group.setEmail(name + "@" + PARTITION + ".example.com");
    return group;
  }
}
