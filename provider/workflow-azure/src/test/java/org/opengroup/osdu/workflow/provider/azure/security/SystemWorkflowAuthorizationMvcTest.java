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

package org.opengroup.osdu.workflow.provider.azure.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opengroup.osdu.core.common.logging.JaxRsDpsLog;
import org.opengroup.osdu.core.common.model.entitlements.AuthorizationResponse;
import org.opengroup.osdu.core.common.model.http.AppException;
import org.opengroup.osdu.core.common.model.http.DpsHeaders;
import org.opengroup.osdu.core.common.provider.interfaces.IAuthorizationService;
import org.opengroup.osdu.workflow.api.WorkflowSystemManagerApi;
import org.opengroup.osdu.workflow.exception.handler.RestExceptionHandler;
import org.opengroup.osdu.workflow.provider.azure.service.AdminAuthorizationServiceImpl;
import org.opengroup.osdu.workflow.provider.interfaces.IWorkflowManagerService;
import org.opengroup.osdu.workflow.security.AuthorizationFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitWebConfig(SystemWorkflowAuthorizationMvcTest.Config.class)
@TestPropertySource(properties = {
    "azure.istio.auth.enabled=true",
    "azure.system.authorizationPartition=opendes"})
class SystemWorkflowAuthorizationMvcTest {
  private static final String GROUP = "service.workflow.system-admin";
  private static final String APPLICATION = "{\"appid\":\"app\",\"ver\":\"1.0\"}";
  private static final String PERSON_V1 = "{\"appid\":\"app\",\"upn\":\"a@example.com\",\"ver\":\"1.0\"}";
  private static final String PERSON_V2 =
      "{\"azp\":\"app\",\"preferred_username\":\"a@example.com\",\"ver\":\"2.0\"}";
  private static final String BODY =
      "{\"workflowName\":\"demo\",\"registrationInstructions\":{\"dagName\":\"demo\"}}";

  @Autowired
  private WebApplicationContext context;

  @Autowired
  private IAuthorizationService authorizationService;

  @Autowired
  private IWorkflowManagerService workflowManagerService;

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    reset(authorizationService, workflowManagerService);
    mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  @Test
  void memberRegistersAndDeletes() throws Exception {
    when(authorizationService.authorizeAny(any(DpsHeaders.class), eq(GROUP)))
        .thenReturn(AuthorizationResponse.builder().user("caller-id").build());

    mockMvc.perform(register(APPLICATION)).andExpect(status().isOk());
    mockMvc.perform(remove(APPLICATION)).andExpect(status().isNoContent());

    verify(workflowManagerService).createSystemWorkflow(any());
    verify(workflowManagerService).deleteSystemWorkflow("demo");
  }

  @ParameterizedTest
  @ValueSource(strings = {APPLICATION, PERSON_V1, PERSON_V2, "{}"})
  void callerOutsideTheGroupGetsForbidden(String claims) throws Exception {
    when(authorizationService.authorizeAny(any(DpsHeaders.class), eq(GROUP)))
        .thenThrow(AppException.createUnauthorized("required roles are missing"));

    mockMvc.perform(register(claims)).andExpect(status().isForbidden());
    mockMvc.perform(remove(claims)).andExpect(status().isForbidden());

    verifyNoInteractions(workflowManagerService);
  }

  @Test
  void entitlementsErrorIsReturnedAndNothingChanges() throws Exception {
    when(authorizationService.authorizeAny(any(DpsHeaders.class), eq(GROUP)))
        .thenThrow(new AppException(503, "Service Unavailable", "Entitlements is unavailable"));

    mockMvc.perform(register(APPLICATION)).andExpect(status().isServiceUnavailable());
    mockMvc.perform(remove(APPLICATION)).andExpect(status().isServiceUnavailable());

    verifyNoInteractions(workflowManagerService);
  }

  private static MockHttpServletRequestBuilder register(String claims) {
    return withCaller(post("/v1/workflow/system"), claims)
        .contentType(MediaType.APPLICATION_JSON).content(BODY);
  }

  private static MockHttpServletRequestBuilder remove(String claims) {
    return withCaller(delete("/v1/workflow/system/demo"), claims);
  }

  private static MockHttpServletRequestBuilder withCaller(
      MockHttpServletRequestBuilder request, String claims) {
    return request.header("x-payload", Base64.getUrlEncoder().withoutPadding()
        .encodeToString(claims.getBytes(StandardCharsets.UTF_8)));
  }

  @Configuration
  @EnableWebMvc
  @Import({AzureIstioSecurityConfig.class, AzureIstioSecurityFilter.class, AuthorizationFilter.class,
      AdminAuthorizationServiceImpl.class, WorkflowSystemManagerApi.class, RestExceptionHandler.class})
  static class Config {
    @Bean
    DpsHeaders dpsHeaders() {
      DpsHeaders headers = new DpsHeaders();
      headers.put(DpsHeaders.AUTHORIZATION, "Bearer token");
      return headers;
    }

    @Bean
    IAuthorizationService authorizationService() {
      return mock(IAuthorizationService.class);
    }

    @Bean
    IWorkflowManagerService workflowManagerService() {
      return mock(IWorkflowManagerService.class);
    }

    @Bean
    JaxRsDpsLog log() {
      return mock(JaxRsDpsLog.class);
    }
  }
}
