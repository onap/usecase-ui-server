/*
 * Copyright (C) 2026 Deutsche Telekom AG and others. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.onap.usecaseui.server;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.onap.usecaseui.server.bean.ServiceInstanceOperations;
import org.onap.usecaseui.server.service.lcm.ServiceLcmService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(classes = UuiServerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "uui-server.client.aai.baseUrl=${wiremock.server.baseUrl}",
        "uui-server.client.aai.apiVersion=v29",
        "uui-server.client.aai.username=test-aai",
        "uui-server.client.aai.password=test-aai",
        "uui-server.client.so.baseUrl=${wiremock.server.baseUrl}",
        "uui-server.client.so.username=test-so",
        "uui-server.client.so.password=test-so",
        "uui-server.client.sdc.base-url=${wiremock.server.baseUrl}",
        "uui-server.client.sdc.username=test-sdc",
        "uui-server.client.sdc.password=test-sdc",
        "uui-server.slicing.service-invariant-uuid=someServiceInvariantUuid",
        "uui-server.slicing.service-uuid=someServiceUuid",
        "uui-server.slicing.global-subscriber-id=someGlobalSubscriberId",
        "uui-server.slicing.service-type=someServiceType",
        "uui-server.ccvpn.globalCustomerId=test-customer",
        "uui-server.ccvpn.serviceType=test-subscription",
        "intents.scheduledTask.enabled=false",
        "intents.deletion-recovery.cron=-",
        "management.tracing.enabled=false"
    })
@EnableWireMock
@EnabledOnOs(value = {OS.LINUX, OS.MAC, OS.WINDOWS}, architectures = {"amd64", "x86_64"})
@DisabledIfSystemProperty(named = "user.name", matches = "root",
    disabledReason = "PostgreSQL requires an unprivileged user")
class UuiServerHttpIntegrationTest {

    private static final String SLICING_API = "/uui-slicing/csmf/5gSlicing";
    private static final String SO_SLICING = "/onap/so/infra/e2eServiceInstances/v3";
    private static final String SO_INTENT = "/so/infra/serviceIntent/v1/create";
    private static final String AAI_CUSTOMERS = "/aai/v29/business/customers/customer/";
    private static final Map<String, Object> SLICING_ORDER = Map.of(
        "slicing_order_info", Map.of("latency", 10, "maxNumberofUEs", 10));

    private static EmbeddedPostgres postgres;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private ServiceLcmService serviceLcmService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @InjectWireMock("wiremock")
    private WireMockServer downstream;

    @BeforeAll
    static void startPostgres() throws IOException, SQLException {
        postgres = EmbeddedPostgres.start();
        try (Connection connection = postgres.getPostgresDatabase().getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/http-integration.sql"));
        }
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @DynamicPropertySource
    static void configureDataSource(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        properties.add("spring.datasource.username", () -> "postgres");
        properties.add("spring.datasource.password", () -> "");
    }

    @AfterEach
    void verifyDownstreamRequestsMatched() {
        downstream.checkForUnmatchedRequests();
    }

    @Test
    void commitsAndRollsBackTransactionBoundOperationWrites() {
        String countOperations = "SELECT count(*) FROM service_instance_operations WHERE operation_id = ?";
        ServiceInstanceOperations committed = new ServiceInstanceOperations(
            "transaction-service", "committed-operation", "1001", "0", null, "2026-01-01 10:00:00", null);
        ServiceInstanceOperations reverted = new ServiceInstanceOperations(
            "transaction-service", "reverted-operation", "1001", "0", null, "2026-01-01 10:00:00", null);

        serviceLcmService.saveOrUpdateServiceInstanceOperation(committed);

        assertThat(jdbc.queryForObject(countOperations, Long.class, "committed-operation")).isEqualTo(1L);

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            serviceLcmService.saveOrUpdateServiceInstanceOperation(reverted);
            assertThat(jdbc.queryForObject(countOperations, Long.class, "reverted-operation")).isEqualTo(1L);
            throw new IllegalStateException("force rollback");
        })).isInstanceOf(IllegalStateException.class).hasMessage("force rollback");

        assertThat(jdbc.queryForObject(countOperations, Long.class, "reverted-operation")).isZero();
        assertThat(applicationContext.getBeansOfType(EntityManagerFactory.class))
            .containsOnlyKeys("entityManagerFactory");
        assertThat(applicationContext.getBeansOfType(PlatformTransactionManager.class))
            .containsOnlyKeys("transactionManager");
        assertThat(transactionManager).isInstanceOfSatisfying(JpaTransactionManager.class,
            manager -> assertThat(manager.getEntityManagerFactory())
                .isSameAs(applicationContext.getBean(EntityManagerFactory.class)));
    }

    @Test
    void deletesExistingIntentModel() {
        String modelName = "http-delete-" + UUID.randomUUID() + ".zip";
        Integer modelId = jdbc.queryForObject(
            "INSERT INTO intent_model (model_name) VALUES (?) RETURNING id", Integer.class, modelName);

        String endpoint = "/intent/deleteModel?modelId={id}";
        ResponseEntity<String> response = http.exchange(endpoint, HttpMethod.DELETE, null, String.class, modelId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo("1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM intent_model WHERE id = ?", Long.class, modelId))
            .isZero();

        ResponseEntity<String> retry = http.exchange(endpoint, HttpMethod.DELETE, null, String.class, modelId);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody()).isEqualTo("0");
    }

    @Test
    void createsSlicingOrder() throws IOException {
        String expectedRequest;
        try (InputStream request = new ClassPathResource("__files/requests/submitOrdersRequest.json")
                .getInputStream()) {
            expectedRequest = new String(request.readAllBytes(), UTF_8);
        }
        downstream.stubFor(post(urlEqualTo(SO_SLICING))
            .withBasicAuth("test-so", "test-so")
            .withHeader("X-FromAppId", equalTo("onap-cli"))
            .withRequestBody(equalToJson(expectedRequest))
            .willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBodyFile("submitOrdersResponse.json")));

        ResponseEntity<JsonNode> response = http.postForEntity(SLICING_API, SLICING_ORDER, JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.requiredAt("/result_header/result_code").asText()).isEqualTo("200");
        assertThat(body.requiredAt("/result_body/service_id").asText()).isEqualTo("someServiceId");
        assertThat(body.requiredAt("/result_body/operation_id").asText()).isEqualTo("someOperationId");
        downstream.verify(1, postRequestedFor(urlEqualTo(SO_SLICING)));
    }

    @Test
    void reportsSlicingOrderCreationFailureWhenSoRejectsTheRequest() {
        downstream.stubFor(post(urlEqualTo(SO_SLICING)).willReturn(aResponse().withStatus(503)));

        ResponseEntity<JsonNode> response = http.postForEntity(SLICING_API, SLICING_ORDER, JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.requiredAt("/result_header/result_code").asText()).isEqualTo("500");
        assertThat(body.requiredAt("/result_header/result_message").asText())
            .isEqualTo("5G slicing order created failed.");
        downstream.verify(1, postRequestedFor(urlEqualTo(SO_SLICING)));
    }

    @Test
    void includesOperationProgressInSlicingOrderList() {
        String aaiOrders = AAI_CUSTOMERS + "5GCustomer/service-subscriptions/service-subscription/5G/service-instances";
        downstream.stubFor(get(urlPathEqualTo(aaiOrders))
            .withQueryParam("service-role", equalTo("communication-service"))
            .willReturn(jsonResponse("""
                {"service-instance": [{"service-instance-id": "slice-1", "service-instance-name": "Test slice",
                  "orchestration-status": "Assigned"}]}
                """, 200)));
        jdbc.update("""
            INSERT INTO service_instance_operations
                (service_instance_id, operation_id, operation_type, operation_progress, start_time)
            VALUES (?, ?, ?, ?, ?)
            """, "slice-1", "operation-1", "1001", "0", "2026-01-01 10:00:00");
        String soProgress = SO_SLICING + "/slice-1/operations/operation-1";
        downstream.stubFor(get(urlEqualTo(soProgress)).willReturn(jsonResponse("""
            {"operation": {"operation": "create", "result": "success", "progress": 100}}
            """, 200)));

        ResponseEntity<JsonNode> response = http.getForEntity(
            SLICING_API + "/orders/status/all/pageNo/1/pageSize/10", JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.requiredAt("/result_header/result_code").asText()).isEqualTo("200");
        assertThat(body.requiredAt("/result_body/record_number").asInt()).isEqualTo(1);
        JsonNode order = body.requiredAt("/result_body/slicing_order_list/0");
        assertThat(order.required("order_id").asText()).isEqualTo("slice-1");
        assertThat(order.required("last_operation_type").asText()).isEqualTo("create");
        assertThat(order.required("last_operation_progress").asText()).isEqualTo("100");
        downstream.verify(1, getRequestedFor(urlPathEqualTo(aaiOrders)));
        downstream.verify(1, getRequestedFor(urlEqualTo(soProgress)));
    }

    @Test
    void createsCcvpnIntentOnlyOnceForConcurrentSubmissions() throws Exception {
        String aaiCustomer = AAI_CUSTOMERS + "test-customer";
        String aaiSubscription = aaiCustomer + "/service-subscriptions/service-subscription/test-subscription";
        String aaiInstance = aaiSubscription + "/service-instances/service-instance/IBN-intent-1";
        String transportNetwork = "$.additionalProperties.transportNetworks[0]";
        downstream.stubFor(post(urlEqualTo(SO_INTENT))
            .withBasicAuth("test-so", "test-so")
            .withRequestBody(matchingJsonPath("$.name", equalTo("Test CCVPN")))
            .withRequestBody(matchingJsonPath("$.additionalProperties.serviceInstanceID", equalTo("cll-intent-1")))
            .withRequestBody(matchingJsonPath(transportNetwork + ".sla.maxBandwidth", equalTo("100")))
            .withRequestBody(matchingJsonPath(
                transportNetwork + ".connectionLinks[0].transportEndpointA", equalTo("access-node")))
            .withRequestBody(matchingJsonPath(
                transportNetwork + ".connectionLinks[0].transportEndpointB", equalTo("cloud-node")))
            .willReturn(jsonResponse("""
                {"jobId": "job-1"}
                """, 200).withFixedDelay(500)));
        downstream.stubFor(get(urlEqualTo(aaiCustomer)).willReturn(jsonResponse("{}", 200)));
        downstream.stubFor(get(urlEqualTo(aaiSubscription)).willReturn(jsonResponse("{}", 200)));
        downstream.stubFor(put(urlEqualTo(aaiInstance))
            .withBasicAuth("test-aai", "test-aai")
            .withRequestBody(matchingJsonPath("$.service-instance-id", equalTo("IBN-intent-1")))
            .withRequestBody(matchingJsonPath("$.bandwidth-total", equalTo("100")))
            .willReturn(aResponse().withStatus(204)));

        Map<String, Object> request = Map.of(
            "instanceId", "intent-1",
            "name", "Test CCVPN",
            "lineNum", "1",
            "cloudPointName", "cloud-node",
            "intentContent", "Connect the access node to the cloud node",
            "accessPointOne", Map.of("name", "access-node", "bandwidth", 100)
        );
        String endpoint = "/intent/createIntentInstance";
        var first = CompletableFuture.supplyAsync(() -> http.postForEntity(endpoint, request, JsonNode.class));
        var second = CompletableFuture.supplyAsync(() -> http.postForEntity(endpoint, request, JsonNode.class));
        assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .filteredOn(response -> response.getStatusCode() == HttpStatus.OK
                        && IntNode.valueOf(200).equals(response.getBody().at("/code")))
                .singleElement().satisfies(response -> assertThat(response.getBody().at("/data").asText())
                        .isEqualTo("OK"));
        downstream.verify(1, postRequestedFor(urlEqualTo(SO_INTENT)));
        downstream.verify(1, getRequestedFor(urlEqualTo(aaiCustomer)));
        downstream.verify(1, getRequestedFor(urlEqualTo(aaiSubscription)));
        downstream.verify(1, putRequestedFor(urlEqualTo(aaiInstance)));
        assertThat(jdbc.queryForMap("""
            SELECT job_id, resource_instance_id, access_point_one_band_width
            FROM ccvpn_instance WHERE instance_id = ?
            """, "intent-1"))
            .containsEntry("job_id", "job-1")
            .containsEntry("resource_instance_id", "cll-intent-1")
            .containsEntry("access_point_one_band_width", 100);
        assertThat(jdbc.queryForMap("""
            SELECT intent_content, business_instance, intent_source
            FROM intent_instance WHERE business_instance_id = ?
            """, "intent-1"))
            .containsEntry("intent_content", "Connect the access node to the cloud node")
            .containsEntry("business_instance", "Test CCVPN")
            .containsEntry("intent_source", 1);
    }

    @Test
    void legacyDeleteCanBeConfirmedOnlyOnceTheSoOperationFinishes() {
        String id = "intent-delete";
        String resourceId = "cll-intent-delete";
        jdbc.update("""
                INSERT INTO ccvpn_instance (instance_id, resource_instance_id, progress, access_point_one_band_width)
                VALUES (?, ?, 100, 100)
                """, id, resourceId);
        String soDelete = "/onap/so/infra/serviceIntent/v1/delete";
        downstream.stubFor(delete(urlEqualTo(soDelete))
                .withRequestBody(matchingJsonPath("$.serviceInstanceID", equalTo(resourceId)))
                .willReturn(jsonResponse("""
                        {"jobId":"{{request.headers.X-ONAP-RequestID}}","status":"processing"}
                        """, 202).withTransformers("response-template")));
        String aaiInstance = AAI_CUSTOMERS + "test-customer/service-subscriptions/service-subscription/test-subscription"
                + "/service-instances/service-instance/IBN-" + id;
        downstream.stubFor(get(urlEqualTo(aaiInstance)).willReturn(jsonResponse("""
                {"resource-version":"1"}
                """, 200)));
        downstream.stubFor(delete(urlPathEqualTo(aaiInstance)).withQueryParam("resource-version", equalTo("1"))
                .willReturn(aResponse().withStatus(204)));

        String endpoint = "/intent/deleteIntentInstance";
        JsonNode legacy = http.exchange(endpoint + "?instanceId=" + id, HttpMethod.DELETE, null, JsonNode.class)
                .getBody();
        assertThat(legacy.at("/data").asText()).isEqualTo("ok");
        String requestId = jdbc.queryForObject(
                "SELECT job_id FROM ccvpn_instance WHERE instance_id = ?", String.class, id);
        assertThat(java.util.UUID.fromString(requestId)).isNotNull();
        String operation = "/onap/so/infra/e2eServiceInstances/v3/" + resourceId + "/operations/" + requestId;
        downstream.stubFor(get(urlEqualTo(operation)).atPriority(10).willReturn(aResponse().withStatus(204)));

        String confirmed = endpoint + "/confirmed?instanceId=" + id;
        JsonNode pending = http.exchange(confirmed + "&attempt=0", HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(pending.at("/data/status").asText()).isEqualTo("pending");
        assertThat(jdbc.queryForObject(
                "SELECT delete_state FROM ccvpn_instance WHERE instance_id = ?", Integer.class, id)).isEqualTo(4);
        downstream.verify(0, getRequestedFor(urlEqualTo(aaiInstance)));

        downstream.stubFor(get(urlEqualTo(operation)).willReturn(jsonResponse("""
                {"operation":{"serviceId":"%s","operationId":"%s","result":"finished","progress":"100"}}
                """.formatted(resourceId, requestId), 200)));
        JsonNode deleted = http.exchange(confirmed, HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(deleted.at("/data").asText()).isEqualTo("deleted");
        assertThat(jdbc.queryForObject(
                "SELECT delete_state FROM ccvpn_instance WHERE instance_id = ?", Integer.class, id)).isEqualTo(3);
        JsonNode retry = http.exchange(confirmed, HttpMethod.DELETE, null, JsonNode.class).getBody();
        assertThat(retry.at("/data").asText()).isEqualTo("already-absent");
        downstream.verify(1, deleteRequestedFor(urlPathEqualTo(aaiInstance)));
        downstream.verify(1, deleteRequestedFor(urlEqualTo(soDelete))
                .withHeader("X-ONAP-RequestID", equalTo(requestId)));
        downstream.verify(1, deleteRequestedFor(urlEqualTo(soDelete)));
    }

    @Test
    void rejectsConfirmedDeletionOfExistingDuplicateIds() {
        String id = "duplicate-delete";
        jdbc.update("""
                INSERT INTO ccvpn_instance (instance_id, resource_instance_id, progress, access_point_one_band_width)
                VALUES (?, ?, 100, 100), (?, ?, 100, 100)
                """, id, "cll-first", id, "cll-second");
        String endpoint = "/intent/deleteIntentInstance/confirmed?instanceId=" + id;
        JsonNode response = http.exchange(endpoint, HttpMethod.DELETE, null, JsonNode.class).getBody();

        assertThat(response.at("/code").asInt()).isNotEqualTo(200);
        assertThat(jdbc.queryForList("SELECT delete_state FROM ccvpn_instance WHERE instance_id = ?",
                Integer.class, id)).containsExactly(0, 0);
        downstream.verify(0, deleteRequestedFor(urlEqualTo("/onap/so/infra/serviceIntent/v1/delete")));
    }
}
