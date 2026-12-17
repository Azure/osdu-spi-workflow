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

import lombok.extern.slf4j.Slf4j;
import org.opengroup.osdu.core.common.model.http.AppException;
import org.opengroup.osdu.core.common.model.http.DpsHeaders;
import org.opengroup.osdu.core.common.provider.interfaces.IAuthorizationService;
import org.opengroup.osdu.workflow.provider.interfaces.IAdminAuthorizationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Slf4j
@Component
public class AdminAuthorizationServiceImpl implements IAdminAuthorizationService {
  static final String SYSTEM_ADMIN_GROUP = "service.workflow.system-admin";

  private final DpsHeaders headers;
  private final IAuthorizationService authorizationService;
  private final String authorizationPartition;

  public AdminAuthorizationServiceImpl(
      final DpsHeaders headers,
      final IAuthorizationService authorizationService,
      @Value("${azure.system.authorizationPartition:}") final String authorizationPartition) {
    this.headers = headers;
    this.authorizationService = authorizationService;
    this.authorizationPartition = authorizationPartition;
  }

  @Override
  public boolean isDomainAdminServiceAccount() {
    if (!StringUtils.hasText(authorizationPartition)) {
      log.error("azure.system.authorizationPartition is not set, refusing the system workflow request");
      return false;
    }

    // A copy, because the Airflow and file share lookups read the partition from the request's headers.
    final DpsHeaders authorizationHeaders = DpsHeaders.createFromMap(headers.getHeaders());
    authorizationHeaders.put(DpsHeaders.DATA_PARTITION_ID, authorizationPartition);
    // Entitlements answers for the impersonated user when this header is present.
    authorizationHeaders.getHeaders().remove(DpsHeaders.ON_BEHALF_OF);

    final String user;
    try {
      user = authorizationService.authorizeAny(authorizationHeaders, SYSTEM_ADMIN_GROUP).getUser();
    } catch (AppException e) {
      // os-core-common reports a caller outside the group as 401.
      if (e.getError().getCode() == HttpStatus.UNAUTHORIZED.value()) {
        return false;
      }
      throw e;
    }
    if (!StringUtils.hasText(user)) {
      return false;
    }

    headers.put(DpsHeaders.USER_EMAIL, user);
    return true;
  }
}
