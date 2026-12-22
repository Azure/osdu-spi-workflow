// Copyright (c) Microsoft Corporation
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

package org.opengroup.osdu.workflow.provider.azure.repository;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opengroup.osdu.azure.cosmosdb.CosmosStore;
import org.opengroup.osdu.core.common.logging.JaxRsDpsLog;
import org.opengroup.osdu.core.common.model.http.DpsHeaders;
import org.opengroup.osdu.workflow.config.AirflowEngineVersionProvider;
import org.opengroup.osdu.workflow.exception.WorkflowNotFoundException;
import org.opengroup.osdu.workflow.logging.AuditLogger;
import org.opengroup.osdu.workflow.model.WorkflowMetadata;
import org.opengroup.osdu.workflow.provider.azure.cache.WorkflowMetadataVmCache;
import org.opengroup.osdu.workflow.provider.azure.config.AzureWorkflowEngineConfig;
import org.opengroup.osdu.workflow.provider.azure.config.CosmosConfig;
import org.opengroup.osdu.workflow.provider.azure.model.WorkflowMetadataDoc;
import org.opengroup.osdu.workflow.provider.interfaces.IAirflowResolver;
import org.opengroup.osdu.workflow.provider.interfaces.IWorkflowRunService;
import org.opengroup.osdu.workflow.service.WorkflowManagerServiceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowMetadataCacheIsolationTest {
  private static final String TENANT_DATABASE = "tenant-db";
  private static final String SYSTEM_DATABASE = "system-db";
  private static final String COLLECTION = "metadata";

  private CosmosStore store;
  private DpsHeaders headers;
  private WorkflowMetadataVmCache cache;
  private WorkflowMetadataRepository tenantRepository;
  private WorkflowSystemMetadataRepository systemRepository;
  private WorkflowManagerServiceImpl manager;

  @BeforeEach
  void setUp() {
    CosmosConfig config = mock(CosmosConfig.class);
    when(config.getDatabase()).thenReturn(TENANT_DATABASE);
    when(config.getSystemdatabase()).thenReturn(SYSTEM_DATABASE);
    when(config.getWorkflowMetadataCollection()).thenReturn(COLLECTION);
    store = mock(CosmosStore.class);
    headers = mock(DpsHeaders.class);
    JaxRsDpsLog logger = mock(JaxRsDpsLog.class);
    AzureWorkflowEngineConfig engineConfig = mock(AzureWorkflowEngineConfig.class);
    cache = new WorkflowMetadataVmCache();
    tenantRepository = new WorkflowMetadataRepository(
        config, store, headers, logger, engineConfig, cache);
    systemRepository = new WorkflowSystemMetadataRepository(
        config, store, logger, engineConfig, cache);
    manager = new WorkflowManagerServiceImpl(
        headers, tenantRepository, systemRepository, mock(IAirflowResolver.class),
        mock(IWorkflowRunService.class), mock(AuditLogger.class),
        mock(AirflowEngineVersionProvider.class));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void partitionAndWorkflowBoundariesRemainDistinct(boolean longerPartitionFirst) {
    givenTenant("alpha", "beta-run", "first-owner");
    givenTenant("alpha-beta", "run", "second-owner");

    if (longerPartitionFirst) {
      tenant("alpha-beta", "run");
    } else {
      tenant("alpha", "beta-run");
    }

    assertEquals("first-owner", tenant("alpha", "beta-run").getCreatedBy());
    assertEquals("second-owner", tenant("alpha-beta", "run").getCreatedBy());
    assertEquals("first-owner", tenant("alpha", "beta-run").getCreatedBy());
    assertEquals("second-owner", tenant("alpha-beta", "run").getCreatedBy());
    verifyTenantRead("alpha", "beta-run");
    verifyTenantRead("alpha-beta", "run");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void tenantAndSystemCacheHitsRemainDistinct(boolean systemFirst) {
    givenTenant("alpha", "run", "tenant-owner");
    givenSystem("alpha-run", "system-owner");
    when(headers.getPartitionId()).thenReturn("alpha");

    if (systemFirst) {
      systemRepository.getSystemWorkflow("alpha-run");
    } else {
      tenantRepository.getWorkflow("run");
    }

    assertEquals("tenant-owner", tenantRepository.getWorkflow("run").getCreatedBy());
    assertEquals("system-owner", systemRepository.getSystemWorkflow("alpha-run").getCreatedBy());
    assertEquals("tenant-owner", tenantRepository.getWorkflow("run").getCreatedBy());
    assertEquals("system-owner", systemRepository.getSystemWorkflow("alpha-run").getCreatedBy());
    verifyTenantRead("alpha", "run");
    verifySystemRead("alpha-run");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deletionInvalidatesOnlyItsOwnScope(boolean deleteSystem) {
    givenTenant("alpha", "run", "tenant-owner");
    givenSystem("alpha-run", "system-owner");
    when(headers.getPartitionId()).thenReturn("alpha");
    tenantRepository.getWorkflow("run");
    systemRepository.getSystemWorkflow("alpha-run");

    if (deleteSystem) {
      systemRepository.deleteSystemWorkflow("alpha-run");
      when(store.findItem(SYSTEM_DATABASE, COLLECTION, "alpha-run", "alpha-run",
          WorkflowMetadataDoc.class)).thenReturn(Optional.empty());

      assertThrows(WorkflowNotFoundException.class,
          () -> systemRepository.getSystemWorkflow("alpha-run"));
      assertEquals("tenant-owner", tenantRepository.getWorkflow("run").getCreatedBy());
      verifyTenantRead("alpha", "run");
    } else {
      tenantRepository.deleteWorkflow("run");
      when(store.findItem("alpha", TENANT_DATABASE, COLLECTION, "run", "run",
          WorkflowMetadataDoc.class)).thenReturn(Optional.empty());

      assertThrows(WorkflowNotFoundException.class, () -> tenantRepository.getWorkflow("run"));
      assertEquals("system-owner", systemRepository.getSystemWorkflow("alpha-run").getCreatedBy());
      verifySystemRead("alpha-run");
    }
  }

  @Test
  void legacyEntriesAreNotReadAsScopedMetadata() {
    cache.put("alpha-run", WorkflowMetadata.builder().createdBy("legacy-owner").build());
    givenTenant("alpha", "run", "tenant-owner");
    givenSystem("alpha-run", "system-owner");

    assertEquals("tenant-owner", tenant("alpha", "run").getCreatedBy());
    assertEquals("system-owner", systemRepository.getSystemWorkflow("alpha-run").getCreatedBy());
  }

  @Test
  void systemFallbackCannotResolveAnotherPartitionsCachedMetadata() {
    givenTenant("alpha", "run", "tenant-owner");
    tenant("alpha", "run");
    when(headers.getPartitionId()).thenReturn("other");

    assertThrows(WorkflowNotFoundException.class, () -> manager.getWorkflowByName("alpha-run"));
  }

  @Test
  void tenantPrecedenceAndLegitimateSystemFallbackArePreserved() {
    givenTenant("alpha", "shared", "tenant-owner");
    givenSystem("shared", "system-owner");
    when(headers.getPartitionId()).thenReturn("alpha");
    assertEquals("tenant-owner", manager.getWorkflowByName("shared").getCreatedBy());

    when(headers.getPartitionId()).thenReturn("other");
    assertEquals("system-owner", manager.getWorkflowByName("shared").getCreatedBy());
    assertEquals("system-owner", manager.getWorkflowByName("shared").getCreatedBy());
    assertThrows(WorkflowNotFoundException.class, () -> manager.getWorkflowByName("missing"));
    verifySystemRead("shared");
  }

  private WorkflowMetadata tenant(String partition, String workflow) {
    when(headers.getPartitionId()).thenReturn(partition);
    return tenantRepository.getWorkflow(workflow);
  }

  private void givenTenant(String partition, String workflow, String owner) {
    when(store.findItem(partition, TENANT_DATABASE, COLLECTION, workflow, workflow,
        WorkflowMetadataDoc.class)).thenReturn(Optional.of(document(workflow, owner)));
  }

  private void givenSystem(String workflow, String owner) {
    when(store.findItem(SYSTEM_DATABASE, COLLECTION, workflow, workflow,
        WorkflowMetadataDoc.class)).thenReturn(Optional.of(document(workflow, owner)));
  }

  private WorkflowMetadataDoc document(String workflow, String owner) {
    return WorkflowMetadataDoc.builder()
        .id(workflow)
        .partitionKey(workflow)
        .workflowName(workflow)
        .createdBy(owner)
        .isRegisteredByWorkflowService(false)
        .registrationInstructions(Collections.emptyMap())
        .build();
  }

  private void verifyTenantRead(String partition, String workflow) {
    verify(store, times(1)).findItem(partition, TENANT_DATABASE, COLLECTION,
        workflow, workflow, WorkflowMetadataDoc.class);
  }

  private void verifySystemRead(String workflow) {
    verify(store, times(1)).findItem(SYSTEM_DATABASE, COLLECTION,
        workflow, workflow, WorkflowMetadataDoc.class);
  }
}
