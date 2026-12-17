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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.stream.Stream;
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
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class AdminAuthorizationServiceImplTest {
  private static final String GROUP = "service.workflow.system-admin";
  private static final String PARTITION = "opendes";
  private static final String USER = "caller-id";

  @Mock
  private IEntitlementsFactory entitlementsFactory;

  @Mock
  private IEntitlementsService entitlementsService;

  @Mock
  private IAuthorizationService allowing;

  // The library's own service, so its status codes are the ones under test.
  private final IAuthorizationService authorizationService = new AuthorizationServiceImpl();

  private final DpsHeaders headers = new DpsHeaders();

  @BeforeEach
  void setUp() {
    ReflectionTestUtils.setField(authorizationService, "factory", entitlementsFactory);
    ReflectionTestUtils.setField(authorizationService, "jaxRsDpsLog", mock(JaxRsDpsLog.class));
    headers.put(DpsHeaders.AUTHORIZATION, "Bearer token");
    headers.put(DpsHeaders.USER_EMAIL, "RootUser");
  }

  @Test
  void memberOfTheGroupIsAllowedAndRecordedAsTheUser() throws Exception {
    callerHolds(USER, "users", GROUP);

    assertTrue(serviceFor(PARTITION).isDomainAdminServiceAccount());
    assertEquals(USER, headers.getUserEmail());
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
