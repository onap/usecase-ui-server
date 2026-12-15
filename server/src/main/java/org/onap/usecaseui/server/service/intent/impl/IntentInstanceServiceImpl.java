/*
 * Copyright (C) 2021 CTC, Inc. and others. All rights reserved.
 *
 * ================================================================================
 * Modifications Copyright (C) 2025 Deutsche Telekom.
 * ================================================================================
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
package org.onap.usecaseui.server.service.intent.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import jakarta.persistence.LockModeType;
import jakarta.servlet.http.HttpServletResponse;
import org.hibernate.query.Query;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.onap.usecaseui.server.bean.csmf.ServiceCreateResult;
import org.onap.usecaseui.server.bean.csmf.SlicingOrder;
import org.onap.usecaseui.server.bean.csmf.SlicingOrderDetail;
import org.onap.usecaseui.server.bean.intent.InstancePerformance;
import org.onap.usecaseui.server.bean.intent.CCVPNInstance;
import org.onap.usecaseui.server.bean.intent.IntentInstance;
import org.onap.usecaseui.server.bean.nsmf.common.ServiceResult;
import org.onap.usecaseui.server.constant.IntentConstant;
import org.onap.usecaseui.server.service.csmf.SlicingService;
import org.onap.usecaseui.server.service.intent.IntentAaiClient;
import org.onap.usecaseui.server.service.intent.IntentInstanceService;
import org.onap.usecaseui.server.service.intent.IntentSoClient;
import org.onap.usecaseui.server.service.intent.config.IntentProperties;
import org.onap.usecaseui.server.service.nsmf.ResourceMgtService;
import org.onap.usecaseui.server.util.ExportUtil;
import org.onap.usecaseui.server.util.Page;
import org.onap.usecaseui.server.util.UuiCommonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import retrofit2.Call;
import retrofit2.Response;

import jakarta.transaction.Transactional;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Transactional
@Service("IntentInstanceService")
public class IntentInstanceServiceImpl implements IntentInstanceService {
    private static final Logger logger = LoggerFactory.getLogger(IntentInstanceServiceImpl.class);
    private static final List<String> GB_COMPANY = Arrays.asList(new String[] {"gbps", "gb"});
    private static final List<String> MB_COMPANY = Arrays.asList(new String[] {"mbps", "mb"});
    private static final int MAX_BANDWIDTH = 6000;
    private static final int MIN_BANDWIDTH = 100;
    private static final int CCVPN_CREATION_LOCK_NAMESPACE = 0x4356504e;
    private static final int SO_DELETION_CONFIRMED = 2;
    private static final int DELETION_CONFIRMED = 3;
    private static final int SO_DELETION_REQUESTED = 4;
    // Keep automatic replays well inside SO's active request retention period.
    private static final long SO_DELETE_REPLAY_WINDOW_MS = TimeUnit.HOURS.toMillis(1);
    private static final ScheduledThreadPoolExecutor deletionDeadlines = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "ccvpn-deletion-deadline");
        thread.setDaemon(true);
        return thread;
    });

    static {
        deletionDeadlines.setRemoveOnCancelPolicy(true);
    }

    private final SlicingService slicingService;
    private final IntentAaiClient intentAaiClient;
    private final IntentSoClient intentSoClient;
    private final SessionFactory sessionFactory;
    private final ResourceMgtService resourceMgtService;
    private final IntentProperties intentProperties;

    public IntentInstanceServiceImpl(SlicingService slicingService, IntentAaiClient intentAaiClient, IntentSoClient intentSoClient, SessionFactory sessionFactory, ResourceMgtService resourceMgtService, IntentProperties intentProperties) {
        this.slicingService = slicingService;
        this.intentAaiClient = intentAaiClient;
        this.intentSoClient = intentSoClient;
        this.sessionFactory = sessionFactory;
        this.resourceMgtService = resourceMgtService;
        this.intentProperties = defaultPropertiesFromFile(intentProperties);
    }

    private IntentProperties defaultPropertiesFromFile(IntentProperties intentProperties) {
        try {
            // kept for backwards-compatibility
            // this should eventually be removed in favor of spring properties binding
            Properties properties = getProperties();
            IntentProperties intentPropertiesFromProps = new IntentProperties();
            intentPropertiesFromProps.setGlobalCustomerId(properties.getProperty("ccvpn.globalCustomerId"));
            intentPropertiesFromProps.setServiceType(properties.getProperty("ccvpn.serviceType"));
            intentPropertiesFromProps.setSubscriberName(properties.getProperty("ccvpn.subscriberName"));
            intentPropertiesFromProps.setSubscriberType(properties.getProperty("ccvpn.subscriberType"));
            return intentPropertiesFromProps;
        } catch (Exception e) {
            return intentProperties;
        }
    }

    private Session getSession() {
        return sessionFactory.openSession();
    }

    @Override
    public Page<CCVPNInstance> queryIntentInstance(CCVPNInstance instance, int currentPage, int pageSize) {
        Page<CCVPNInstance> page = new Page<CCVPNInstance>();
        int allRow =this.getAllCount(instance,currentPage,pageSize);
        int offset = page.countOffset(currentPage, pageSize);
        Session session = getSession();
        try{
            StringBuffer hql =new StringBuffer("from CCVPNInstance a where deleteState = 0");
            if (null != instance) {
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getInstanceId())) {
                    String ver =instance.getInstanceId();
                    hql.append(" and a.instanceId = '"+ver+"'");
                }
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getJobId())) {
                    String ver =instance.getJobId();
                    hql.append(" and a.jobId = '"+ver+"'");
                }
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getStatus())) {
                    String ver =instance.getStatus();
                    hql.append(" and a.status = '"+ver+"'");
                }
            }
            hql.append(" order by id");
            logger.info("AlarmsHeaderServiceImpl queryIntentInstance: instance={}", instance);
            Query query = session.createQuery(hql.toString());
            query.setFirstResult(offset);
            query.setMaxResults(pageSize);
            List<CCVPNInstance> list= query.list();
            page.setPageNo(currentPage);
            page.setPageSize(pageSize);
            page.setTotalRecords(allRow);
            page.setList(list);
            return page;
        } catch (Exception e) {
            logger.error("exception occurred while performing AlarmsHeaderServiceImpl queryAlarmsHeader. Details:" + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }


    public int getAllCount(CCVPNInstance instance, int currentPage, int pageSize) {
        Session session = getSession();
        try{
            StringBuffer count=new StringBuffer("select count(*) from CCVPNInstance a where deleteState = 0");
            if (null != instance) {
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getInstanceId())) {
                    String ver =instance.getInstanceId();
                    count.append(" and a.instanceId = '"+ver+"'");
                }
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getJobId())) {
                    String ver =instance.getJobId();
                    count.append(" and a.jobId = '"+ver+"'");
                }
                if(UuiCommonUtil.isNotNullOrEmpty(instance.getStatus())) {
                    String ver =instance.getStatus();
                    count.append(" and a.status = '"+ver+"'");
                }
            }
            Query query = session.createQuery(count.toString());
            long q=(long)query.uniqueResult();
            return (int)q;
        } catch (Exception e) {
            logger.error("exception occurred while performing IntentInstanceServiceImpl getAllCount. Details:" + e.getMessage());
            return -1;
        } finally {
            session.close();
        }
    }

    @Override
    public int createCCVPNInstance(CCVPNInstance instance) {
        Session session = getSession();
        Transaction tx = null;
        try{

            if (instance == null || instance.getInstanceId() == null || instance.getInstanceId().isBlank()) {
                logger.error("Missing CCVPN instance ID");
                return 0;
            }
            tx = session.beginTransaction();
            // Serialize creates for the same ID across UUI replicas, including IDs with no row yet.
            session.doWork(connection -> {
                try (var lock = connection.prepareStatement("select pg_advisory_xact_lock(?, ?)")) {
                    lock.setInt(1, CCVPN_CREATION_LOCK_NAMESPACE);
                    lock.setInt(2, instance.getInstanceId().hashCode());
                    lock.setQueryTimeout(10);
                    lock.execute();
                }
            });
            Long existingCount = session.createQuery(
                    "select count(*) from CCVPNInstance where instanceId = :instanceId", Long.class)
                    .setParameter("instanceId", instance.getInstanceId()).uniqueResult();
            if (existingCount != null && existingCount > 0) {
                logger.warn("CCVPN instance ID {} has already been used", instance.getInstanceId());
                tx.commit();
                return 0;
            }
            String jobId = createIntentInstanceToSO(instance);
            if (null == jobId){
                logger.error("create Instance error：jobId is null");
                tx.rollback();
                return 0;
            }
            instance.setJobId(jobId);
            instance.setResourceInstanceId("cll-"+instance.getInstanceId());
            saveIntentInstanceToAAI(null, instance);

            session.save(instance);
            tx.commit();
            return 1;
        } catch (Exception e) {
            if (tx != null) {
                tx.rollback();
            }
            logger.error("Details:" + e.getMessage());
            return 0;
        } finally {
            session.close();
        }
    }

    public String createIntentInstanceToSO(CCVPNInstance instance) throws IOException {
        Map<String, Object> params = new HashMap<>();
        params.put("name", instance.getName());
        params.put("modelInvariantUuid", "6790ab0e-034f-11eb-adc1-0242ac120002");
        params.put("modelUuid", "6790ab0e-034f-11eb-adc1-0242ac120002");
        params.put("globalSubscriberId", "IBNCustomer");
        params.put("subscriptionServiceType", "IBN");
        params.put("serviceType", "CLL");
        Map<String, Object> additionalProperties = new HashMap<>();
        additionalProperties.put("enableSdnc", "true");
        additionalProperties.put("serviceInstanceID", "cll-" + instance.getInstanceId());
        List<Map<String, Object>> transportNetworks = new ArrayList<>();
        Map<String, Object> transportNetwork = new HashMap<>();
        transportNetwork.put("id", "");
        Map<String, Object> sla = new HashMap<>();
        sla.put("latency", "2");
        sla.put("maxBandwidth", instance.getAccessPointOneBandWidth());
        List<Map<String, Object>> connectionLinks = new ArrayList<>();
        Map<String, Object> connectionLink = new HashMap<>();
        connectionLink.put("name", "");
        connectionLink.put("transportEndpointA", instance.getAccessPointOneName());
        connectionLink.put("transportEndpointB", instance.getCloudPointName());
        connectionLinks.add(connectionLink);
        if (instance.getProtectStatus() == 1) {
            sla.put("protectionType", instance.getProtectionType());
            connectionLink.put("transportEndpointBProtection", instance.getProtectionCloudPointName());
        }
        transportNetwork.put("sla", sla);
        transportNetwork.put("connectionLinks", connectionLinks);
        transportNetworks.add(transportNetwork);
        additionalProperties.put("transportNetworks", transportNetworks);
        params.put("additionalProperties",additionalProperties);

        okhttp3.RequestBody requestBody = okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
        Response<JSONObject> response = intentSoClient.createIntentInstance(requestBody).execute();
        if (response.isSuccessful()) {
            return response.body().getString("jobId");
        }
        return null;
    }

    @Override
    public void getIntentInstanceProgress() {
        for (CCVPNInstance instance : getInstanceByFinishedFlag("0")) {
            try {
                int progress = getProgressByJobId(instance);
                saveProgress(instance, progress, progress >= 100 ? "1" : null);
            } catch (Exception e) {
                logger.info("Could not update CCVPN progress for {}", instance.getInstanceId(), e);
            }
        }
    }

    @Override
    public void getIntentInstanceCreateStatus() {
        for (CCVPNInstance instance : getInstanceByFinishedFlag("0")) {
            try {
                int flag = getCreateStatusByJobId(instance);
                if (flag > 0) {
                    saveProgress(instance, null, String.valueOf(flag));
                }
            } catch (Exception e) {
                logger.info("Could not update CCVPN creation status for {}", instance.getInstanceId(), e);
            }
        }
    }

    private void saveProgress(CCVPNInstance snapshot, Integer progress, String status) throws IOException {
        try (Session session = getSession()) {
            Transaction transaction = session.beginTransaction();
            try {
                CCVPNInstance current = session.find(
                        CCVPNInstance.class, snapshot.getId(), LockModeType.PESSIMISTIC_WRITE);
                if (current != null && current.getDeleteState() == 0
                        && Objects.equals(current.getJobId(), snapshot.getJobId())) {
                    if (progress != null) {
                        current.setProgress(progress);
                    }
                    if (status != null) {
                        current.setStatus(status);
                        String aaiId = IntentConstant.INTENT_INSTANCE_ID_PREFIX + "-" + current.getInstanceId();
                        saveIntentInstanceToAAI(aaiId, current);
                    }
                }
                transaction.commit();
            } catch (IOException | RuntimeException e) {
                transaction.rollback();
                throw e;
            }
        }
    }

    private int getProgressByJobId(CCVPNInstance instance) throws IOException {
        Response<JSONObject> response = intentSoClient.queryOperationProgress(instance.getResourceInstanceId(), instance.getJobId()).execute();
        logger.debug(response.toString());
        if (response.isSuccessful()) {
            if (response.body().containsKey("operation")) {
                return response.body().getJSONObject("operation").getInteger("progress");
            }
        }
        return -1;
    }

    private int getCreateStatusByJobId(CCVPNInstance instance) throws IOException {
        if (instance == null || instance.getResourceInstanceId() == null) {
            return -1;
        }
        Response<JSONObject> response = intentAaiClient.getInstanceInfo(instance.getResourceInstanceId()).execute();
        logger.debug(response.toString());
        if (response.isSuccessful()) {
            String status = response.body().getString("orchestration-status");
            if ("created".equals(status)) {
                return 1;
            }
            return 0;
        }
        logger.error("getIntentInstance Create Statue Error:" + response.toString());
        return -1;
    }

    private List<CCVPNInstance> getInstanceByFinishedFlag(String flag) {
        Session session = getSession();
        try{
            StringBuffer sql=new StringBuffer("from CCVPNInstance where deleteState = 0 and status = '" + flag + "'");

            Query query = session.createQuery(sql.toString());
            List<CCVPNInstance> q=(List<CCVPNInstance>) query.list();
            logger.debug(q.toString());
            return q;
        } catch (Exception e) {
            logger.error("exception occurred while performing IntentInstanceServiceImpl getNotFinishedJobId. Details:" + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }


    @Override
    public List<CCVPNInstance> getFinishedInstanceInfo() {
        Session session = getSession();
        try{
            StringBuffer count=new StringBuffer("from CCVPNInstance where status = '1' and deleteState = 0");

            Query query = session.createQuery(count.toString());
            List<CCVPNInstance> q=(List<CCVPNInstance>) query.list();
            logger.debug(q.toString());
            return q;
        } catch (Exception e) {
            logger.error("exception occurred while performing IntentInstanceServiceImpl getNotFinishedJobId. Details:" + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }

    @Override
    public void getIntentInstanceBandwidth() throws IOException {
        List<CCVPNInstance> instanceList = getInstanceByFinishedFlag("1");
        for (CCVPNInstance instance : instanceList) {
            String serviceInstanceId = instance.getResourceInstanceId();
            Response<JSONObject> response = intentAaiClient.getInstanceNetworkInfo(serviceInstanceId).execute();
            if (!response.isSuccessful()) {
                logger.error("get Intent-Instance Bandwidth error:" + response.toString());
                continue;
            }
            JSONObject responseBody = response.body();
            JSONObject allottedResource = responseBody.getJSONObject("allotted-resources").getJSONArray("allotted-resource").getJSONObject(0);
            JSONArray relationshipList = allottedResource.getJSONObject("relationship-list").getJSONArray("relationship");
            String networkPolicyId = null;
            for (int i = 0; i<relationshipList.size();i++) {
                if ("network-policy".equals(relationshipList.getJSONObject(i).getString("related-to"))) {
                    JSONArray datas = relationshipList.getJSONObject(i).getJSONArray("relationship-data");
                    for (int j = 0; j<relationshipList.size();j++) {
                        if ("network-policy.network-policy-id".equals(datas.getJSONObject(j).getString("relationship-key"))) {
                            networkPolicyId = datas.getJSONObject(j).getString("relationship-value");
                            break;
                        }
                    }
                    break;
                }
            }
            if (networkPolicyId== null) {
                logger.error("get network Policy Id exception. serviceInstanceId:" + instance.getResourceInstanceId());
                continue;
            }

            Response<JSONObject> networkPolicyInfoResponse = intentAaiClient.getInstanceNetworkPolicyInfo(networkPolicyId).execute();
            if (!networkPolicyInfoResponse.isSuccessful()) {
                logger.error("get Intent-Instance networkPolicyInfo error:" + networkPolicyInfoResponse.toString());
                continue;
            }
            JSONObject networkPolicyInfo = networkPolicyInfoResponse.body();
            int maxBandwidth =  networkPolicyInfo.getIntValue("max-bandwidth") * 1000;
            InstancePerformance instancePerformance = new InstancePerformance();
            instancePerformance.setMaxBandwidth(maxBandwidth);
            instancePerformance.setResourceInstanceId(instance.getResourceInstanceId());
            instancePerformance.setJobId(instance.getJobId());
            instancePerformance.setDate(new Date());

            Response<JSONObject> metadatumResponse = intentAaiClient.getInstanceBandwidth(serviceInstanceId).execute();
            if (!metadatumResponse.isSuccessful()) {
                logger.error("get Intent-Instance metadatum error:" + metadatumResponse.toString());
                continue;
            }else {
                logger.debug("get Intent-Instance metadatum ok: instance id:" + instance.getInstanceId() + ", metadatum info:" + metadatumResponse.toString());
            }
            JSONObject metadatum = metadatumResponse.body();
            JSONArray metadatumArr = metadatum.getJSONArray("metadatum");
            int metaval = -1;
            for (int i = 0; i < metadatumArr.size(); i++) {
                if (metaval == -1 || metaval > metadatumArr.getJSONObject(i).getIntValue("metaval")) {
                    metaval = metadatumArr.getJSONObject(i).getIntValue("metaval");
                }
            }
            instancePerformance.setBandwidth(metaval);

            Session session = getSession();
            Transaction tx = null;
            try{
                tx = session.beginTransaction();
                session.save(instancePerformance);
                tx.commit();
            } catch (Exception e) {
                if(tx!=null){
                    tx.rollback();
                }
                logger.error("Details:" + e.getMessage());
            } finally {
                session.close();
            }


        }
    }

    @Override
    public void deleteIntentInstance(String instanceId) {
        try {
            deleteCcvpnInstance(instanceId, DeletionMode.REQUEST, 10000);
        } catch (IOException | RuntimeException e) {
            logger.error("Could not start CCVPN deletion for {}", instanceId, e);
        }
    }

    @Override
    public void resumeCcvpnDeletions() {
        List<String> instanceIds;
        try (Session session = getSession()) {
            instanceIds = session.createQuery(
                    "select distinct instanceId from CCVPNInstance where deleteState in (:states)", String.class)
                    .setParameterList("states", List.of(SO_DELETION_REQUESTED, SO_DELETION_CONFIRMED))
                    .getResultList();
        }
        for (String instanceId : instanceIds) {
            try {
                deleteCcvpnInstance(instanceId, DeletionMode.RECOVERY, 10000);
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not resume CCVPN deletion for {}", instanceId, e);
            }
        }
    }

    private void deleteInstanceToSO(String serviceInstanceId) throws IOException {
        intentSoClient.deleteIntentInstance(intentDeletionRequest(serviceInstanceId)).execute();
    }

    @Override
    public Object confirmIntentInstanceDeletion(String instanceId, Integer attempt, long timeoutMillis)
            throws IOException {
        if (attempt != null && attempt != 0) {
            throw new IllegalArgumentException("Invalid SO deletion poll");
        }
        return deleteCcvpnInstance(instanceId, attempt == null ? DeletionMode.REQUEST : DeletionMode.POLL,
                timeoutMillis);
    }

    private enum DeletionMode {
        REQUEST, POLL, RECOVERY
    }

    private Object deleteCcvpnInstance(String instanceId, DeletionMode mode, long timeoutMillis) throws IOException {
        if (timeoutMillis <= 0) {
            throw new java.net.SocketTimeoutException("CCVPN deletion deadline expired");
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(timeoutMillis, 10000));
        DeletionStep step = confirmSoDeletion(instanceId, mode, deadline);
        if (step.submission() != null) {
            submitReservedDeletion(instanceId, step, deadline);
        }
        return switch (step.outcome()) {
            case "deleted" -> finishConfirmedDeletion(instanceId, step.rowId(), deadline);
            case "pending" -> Map.of("status", "pending", "attempt", 0);
            default -> step.outcome();
        };
    }

    private void submitReservedDeletion(String instanceId, DeletionStep step, long deadline) throws IOException {
        DeletionSubmission submission = step.submission();
        try (Session session = getSession()) {
            Transaction transaction = session.beginTransaction();
            try {
                CCVPNInstance instance = lockCcvpnForDeletion(session, instanceId, deadline);
                if (instance.getId() == step.rowId() && instance.getDeleteState() == SO_DELETION_REQUESTED
                        && submission.requestId().equals(instance.getJobId())) {
                    Response<JSONObject> current = executeBefore(
                            intentSoClient.queryIntentDeletion(submission.requestId()), deadline);
                    if (current.code() == 404) {
                        submitToSO(submission, deadline);
                    } else if (!current.isSuccessful()) {
                        throw new IOException("SO deletion lookup returned HTTP " + current.code()
                                + " for request " + submission.requestId());
                    }
                }
                transaction.commit();
            } catch (IOException | RuntimeException e) {
                transaction.rollback();
                throw e;
            }
        }
    }

    private void submitToSO(DeletionSubmission submission, long deadline) throws IOException {
        Response<JSONObject> submitted = executeBefore(intentSoClient.deleteIntentInstance(
                intentDeletionRequest(submission.resourceId()), submission.requestId()), deadline);
        if (submitted.isSuccessful()) {
            JSONObject body = submitted.body();
            if (body == null || !submission.requestId().equals(body.getString("jobId"))) {
                throw new IOException("SO did not use the CCVPN request ID as the deletion operation ID: "
                        + submission.requestId());
            }
            return;
        }
        String error = submitted.errorBody() == null ? "" : submitted.errorBody().string();
        if (submitted.code() == 400 && error.contains(submission.requestId())
                && error.contains("already exists in the RequestDB")) {
            return;
        }
        throw new IOException("SO rejected CCVPN deletion with HTTP " + submitted.code()
                + " for request " + submission.requestId());
    }

    private record DeletionSubmission(String resourceId, String requestId) { }

    private record DeletionStep(int rowId, String outcome, DeletionSubmission submission) {
        DeletionStep(int rowId, String outcome) {
            this(rowId, outcome, null);
        }
    }

    private DeletionStep confirmSoDeletion(String instanceId, DeletionMode mode, long deadline)
            throws IOException {
        try (Session session = getSession()) {
            Transaction transaction = session.beginTransaction();
            try {
                CCVPNInstance instance = lockCcvpnForDeletion(session, instanceId, deadline);
                DeletionStep step = switch (instance.getDeleteState()) {
                    case DELETION_CONFIRMED -> new DeletionStep(instance.getId(), "already-absent");
                    case SO_DELETION_CONFIRMED -> new DeletionStep(instance.getId(), "deleted");
                    case SO_DELETION_REQUESTED -> checkSoDeletion(instance, mode, deadline);
                    case 0 -> {
                        if (mode != DeletionMode.REQUEST) {
                            throw new IOException("No pending SO deletion for " + instanceId);
                        }
                        yield reserveSoDeletion(instance);
                    }
                    default -> throw new IOException("Unknown CCVPN deletion state for " + instanceId);
                };
                // Commit the reservation before sending any request to SO.
                transaction.commit();
                return step;
            } catch (IOException | RuntimeException e) {
                transaction.rollback();
                throw e;
            }
        }
    }

    private DeletionStep reserveSoDeletion(CCVPNInstance instance) throws IOException {
        String resourceId = instance.getResourceInstanceId();
        if (resourceId == null || resourceId.isBlank()) {
            throw new IOException("No SO resource ID for CCVPN instance " + instance.getInstanceId());
        }
        String requestId = newDeletionRequestId().toString();
        // Preserve the in-flight UUID even if the caller loses the SO submission response.
        instance.setJobId(requestId);
        instance.setDeleteState(SO_DELETION_REQUESTED);
        return new DeletionStep(instance.getId(), "pending", new DeletionSubmission(resourceId, requestId));
    }

    private static UUID newDeletionRequestId() {
        // UUIDv7 keeps the reservation time in the existing job_id column.
        UUID entropy = UUID.randomUUID();
        long timestamp = System.currentTimeMillis() << 16;
        return new UUID(timestamp | 0x7000L | (entropy.getMostSignificantBits() & 0xfffL),
                entropy.getLeastSignificantBits());
    }

    private String finishConfirmedDeletion(String instanceId, int rowId, long deadline) throws IOException {
        try (Session session = getSession()) {
            Transaction transaction = session.beginTransaction();
            try {
                CCVPNInstance instance = lockCcvpnForDeletion(session, instanceId, deadline);
                if (instance.getId() != rowId) {
                    throw new IOException("CCVPN instance was replaced before AAI cleanup: " + instanceId);
                }
                if (instance.getDeleteState() == DELETION_CONFIRMED) {
                    transaction.commit();
                    return "already-absent";
                }
                removeIntentInstanceFromAai(IntentConstant.INTENT_INSTANCE_ID_PREFIX + "-" + instanceId, deadline);
                remainingDeletionTime(deadline);
                instance.setDeleteState(DELETION_CONFIRMED);
                transaction.commit();
                return "deleted";
            } catch (IOException | RuntimeException e) {
                transaction.rollback();
                throw e;
            }
        }
    }

    private CCVPNInstance lockCcvpnForDeletion(Session session, String instanceId, long deadline) throws IOException {
        List<CCVPNInstance> instances = session.createQuery(
                "from CCVPNInstance where instanceId = :instanceId", CCVPNInstance.class)
                .setParameter("instanceId", instanceId).setLockMode(LockModeType.PESSIMISTIC_WRITE).setMaxResults(2)
                .setTimeout(1 + (int) TimeUnit.NANOSECONDS.toSeconds(remainingDeletionTime(deadline) - 1))
                .getResultList();
        if (instances.isEmpty()) {
            throw new IOException("Missing CCVPN instance and its SO deletion outcome: " + instanceId);
        }
        if (instances.size() > 1) {
            throw new IOException("Multiple CCVPN rows for instance " + instanceId);
        }
        return instances.get(0);
    }

    private DeletionStep checkSoDeletion(CCVPNInstance instance, DeletionMode mode, long deadline) throws IOException {
        int rowId = instance.getId();
        String requestId = instance.getJobId();
        String resourceId = instance.getResourceInstanceId();
        Response<JSONObject> report = executeBefore(
                intentSoClient.queryIntentDeletionOperation(resourceId, requestId), deadline);
        if (report.code() == 204 || report.code() == 404) {
            return recoverMissingSoOperation(instance, mode, deadline);
        }
        if (!report.isSuccessful() || report.body() == null) {
            throw new IOException("SO deletion operation returned HTTP " + report.code() + " for request " + requestId);
        }
        JSONObject operation = report.body().getJSONObject("operation");
        if (operation == null || !requestId.equals(operation.getString("operationId"))
                || !resourceId.equals(operation.getString("serviceId"))) {
            throw new IOException("SO returned a mismatched CCVPN operation for request " + requestId);
        }
        String result = operation.getString("result");
        if ("FINISHED".equalsIgnoreCase(result)) {
            instance.setDeleteState(SO_DELETION_CONFIRMED);
            return new DeletionStep(rowId, "deleted");
        }
        if ("ERROR".equalsIgnoreCase(result) || "FAILED".equalsIgnoreCase(result)
                || "TIMEOUT".equalsIgnoreCase(result)) {
            if (mode != DeletionMode.REQUEST) {
                throw new IOException("SO CCVPN deletion " + requestId + " ended with result " + result);
            }
            return reserveSoDeletion(instance);
        }
        return new DeletionStep(rowId, "pending");
    }

    private DeletionStep recoverMissingSoOperation(CCVPNInstance instance, DeletionMode mode, long deadline)
            throws IOException {
        String requestId = instance.getJobId();
        Response<JSONObject> request = executeBefore(intentSoClient.queryIntentDeletion(requestId), deadline);
        if (request.isSuccessful()) {
            // The orchestration record is useful for deduplication. It does not report the CLL outcome.
            return new DeletionStep(instance.getId(), "pending");
        }
        if (request.code() != 404) {
            throw new IOException("SO deletion lookup returned HTTP " + request.code() + " for request " + requestId);
        }
        UUID reserved = UUID.fromString(requestId);
        long age = System.currentTimeMillis() - (reserved.getMostSignificantBits() >>> 16);
        if (reserved.version() != 7 || age < 0 || age >= SO_DELETE_REPLAY_WINDOW_MS) {
            throw new IOException("SO request " + requestId + " is missing outside the CCVPN replay window");
        }
        if (mode == DeletionMode.POLL) {
            return new DeletionStep(instance.getId(), "pending");
        }
        return new DeletionStep(instance.getId(), "pending",
                new DeletionSubmission(instance.getResourceInstanceId(), requestId));
    }

    private void removeIntentInstanceFromAai(String instanceId, long deadline) throws IOException {
        String customer = intentProperties.getGlobalCustomerId();
        String service = intentProperties.getServiceType();
        Response<JSONObject> current = executeBefore(
                intentAaiClient.queryServiceInstance(customer, service, instanceId), deadline);
        if (current.code() == 404) {
            return;
        }
        if (!current.isSuccessful() || current.body() == null) {
            throw new IOException("AAI lookup for CCVPN deletion returned HTTP " + current.code());
        }
        Response<Void> removed = executeBefore(intentAaiClient.deleteServiceInstance(customer, service, instanceId,
                current.body().getString("resource-version")), deadline);
        if (!removed.isSuccessful() && removed.code() != 404) {
            throw new IOException("AAI CCVPN deletion returned HTTP " + removed.code());
        }
    }

    private static long remainingDeletionTime(long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new java.net.SocketTimeoutException("CCVPN deletion deadline expired");
        }
        return remaining;
    }

    private static <T> Response<T> executeBefore(Call<T> call, long deadline) throws IOException {
        ScheduledFuture<?> timeout = deletionDeadlines.schedule(call::cancel, remainingDeletionTime(deadline),
                TimeUnit.NANOSECONDS);
        try {
            return call.execute();
        } finally {
            timeout.cancel(false);
        }
    }

    private okhttp3.RequestBody intentDeletionRequest(String serviceInstanceId) {
        JSONObject params = new JSONObject();
        params.put("serviceInstanceID", serviceInstanceId);
        params.put("globalSubscriberId", "IBNCustomer");
        params.put("subscriptionServiceType", "IBN");
        params.put("serviceType", "CLL");
        JSONObject additionalProperties = new JSONObject();
        additionalProperties.put("enableSdnc", "true");
        params.put("additionalProperties", additionalProperties);
        return okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
    }

    @Override
    public void activeIntentInstance(String instanceId) {
        CCVPNInstance instance = null;
        Session session = getSession();
        Transaction tx = null;
        try {
            tx = session.beginTransaction();
            instance = (CCVPNInstance)session.createQuery("from CCVPNInstance where deleteState = 0 and instanceId = :instanceId and status = :status")
                    .setParameter("instanceId", instanceId).setParameter("status", "3")
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE).uniqueResult();
            logger.info("get instance OK, id=" + instanceId);

            if (instance == null) {
                tx.commit();
                return;
            }

            String jobId = createIntentInstanceToSO(instance);
            instance.setStatus("0");
            instance.setJobId(jobId);
            session.save(instance);
            tx.commit();

        }catch (Exception e) {
            if(tx!=null){
                tx.rollback();
            }
            logger.error("active instance to SO error :" + e);
        } finally {
            session.close();
        }
    }

    public void invalidIntentInstance(String instanceId) {
        CCVPNInstance instance = null;
        Session session = getSession();
        Transaction tx = null;
        try {
            tx = session.beginTransaction();
            instance = (CCVPNInstance)session.createQuery("from CCVPNInstance where deleteState = 0 and instanceId = :instanceId")
                    .setParameter("instanceId", instanceId).setLockMode(LockModeType.PESSIMISTIC_WRITE).uniqueResult();
            logger.info("get instance OK, id=" + instanceId);

            if (instance == null) {
                tx.commit();
                return;
            }
            deleteInstanceToSO(instance.getInstanceId());
            instance.setStatus("3");
            session.save(instance);
            session.flush();
            tx.commit();

        }catch (Exception e) {
            if(tx!=null){
                tx.rollback();
            }
            logger.error("invalid instance to SO error :" + e);
        } finally {
            session.close();
        }
    }

    @Override
    public Map<String, Object> queryInstancePerformanceData(String instanceId) {
        Session session = getSession();
        try {
            String hql = "from CCVPNInstance i, InstancePerformance p where i.resourceInstanceId = p.resourceInstanceId and  i.instanceId = :instanceId and i.deleteState = 0 order by p.date";
            Query query = session.createQuery(hql).setParameter("instanceId", instanceId);
            List<Object[]> queryResult= query.list();
            List<String> date = new ArrayList<>();
            List<Integer> bandwidth = new ArrayList<>();
            List<Integer> maxBandwidth = new ArrayList<>();
            SimpleDateFormat ft = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
            for (int i = queryResult.size() > 50? queryResult.size() - 50 : 0; i < queryResult.size(); i++) {
                Object[] o = queryResult.get(i);
                InstancePerformance performance = (InstancePerformance) o[1];
                date.add(ft.format(performance.getDate()));
                bandwidth.add(performance.getBandwidth());
                maxBandwidth.add(performance.getMaxBandwidth());
            }
            Map<String, Object> xAxis = new HashMap<>();
            xAxis.put("data",date);
            Map<String, Object> bandwidthData = new HashMap<>();
            bandwidthData.put("data",bandwidth);
            Map<String, Object> maxBandwidthData = new HashMap<>();
            maxBandwidthData.put("data",maxBandwidth);
            List<Map<String, Object>> series = new ArrayList<>();
            series.add(bandwidthData);
            series.add(maxBandwidthData);

            Map<String, Object> result = new HashMap<>();
            result.put("xAxis", xAxis);
            result.put("series", series);

            return result;
        }catch (Exception e) {
            logger.error("invalid instance to SO error :" + e);
            throw e;
        } finally {
            session.close();
        }
    }

    @Override
    public Object queryAccessNodeInfo() throws IOException {
        Map<String, Object> result = new HashMap<>();
        List<String> accessNodeList = new ArrayList<>();
        List<String> cloudAccessNodeList = new ArrayList<>();
        Response<JSONObject> response = intentAaiClient.queryNetworkRoute().execute();
        if (!response.isSuccessful()) {
            logger.error(response.toString());
            throw new RuntimeException("Query Access Node Info Error");
        }
        JSONObject body = response.body();
        JSONArray data = body.getJSONArray("network-route");
        for (int i = 0; i<data.size(); i++) {
            JSONObject nodeInfo = data.getJSONObject(i);
            if ("ROOT".equals(nodeInfo.getString("type"))) {
                cloudAccessNodeList.add(nodeInfo.getString("route-id")+"("+nodeInfo.getString("data-source")+")");
            }
            else {
                accessNodeList.add(nodeInfo.getString("route-id")+"("+nodeInfo.getString("data-source")+")");
            }
            IntentConstant.NetWorkNodeAlias.put(nodeInfo.getString("route-id"), nodeInfo.getString("route-id")+"("+nodeInfo.getString("data-source")+")");
        }
        result.put("accessNodeList",accessNodeList);
        result.put("cloudAccessNodeList",cloudAccessNodeList);
        return result;
    }

    @Override
    public JSONObject getInstanceStatus(JSONArray ids) {
        Session session = getSession();
        try {
            JSONObject result = new JSONObject();
            JSONArray instanceInfos = new JSONArray();
            String hql = "from CCVPNInstance i where i.deleteState = 0 and i.instanceId in (:ids)";
            Query query = session.createQuery(hql).setParameter("ids", ids);
            List<CCVPNInstance> queryResult= query.list();
            if (queryResult != null && queryResult.size() > 0) {
                for (CCVPNInstance instance : queryResult) {
                    JSONObject instanceInfo = new JSONObject();
                    instanceInfo.put("id", instance.getInstanceId());
                    instanceInfo.put("status", instance.getStatus());
                    instanceInfos.add(instanceInfo);
                }
            }
            result.put("IntentInstances",instanceInfos);
            return result;

        } catch (Exception e) {
            logger.error("get Instance status error : " + e.getMessage());
            throw e;
        } finally {
            session.close();
        }
    }


    public String formatBandwidth(String strValue) {
        String ret;
        Pattern pattern = Pattern.compile("(\\d+)([\\w ]*)");
        Matcher matcher = pattern.matcher(strValue);


        int dataRate = 100;
        if (matcher.matches()) {
            dataRate = Integer.parseInt(matcher.group(1));
            String company = matcher.group(2).trim().toLowerCase();
            if (GB_COMPANY.contains(company)) {
                dataRate = dataRate * 1000;
            }
            else if (!MB_COMPANY.contains(company)) {
                dataRate = 100;
            }
            dataRate = dataRate < MIN_BANDWIDTH ? MIN_BANDWIDTH : (dataRate > MAX_BANDWIDTH ? MAX_BANDWIDTH : dataRate);
        }
        ret = dataRate + "";
        return ret;
    }


    public String formatCloudPoint(String cloudPoint) {
        String cloudPointAlias = "";
        switch (cloudPoint) {
            case "Cloud one" :
                cloudPointAlias = "tranportEp_dst_ID_212_1";
                break;
        }
        return cloudPointAlias;
    }

    public String formatAccessPoint(String accessPoint) {
        String accessPointAlias = "";
        switch (accessPoint) {
            case "Access one" :
                accessPointAlias = "tranportEp_src_ID_111_1";
                break;
            case "Access two" :
                accessPointAlias = "tranportEp_src_ID_111_2";
                break;
            case "Access three" :
                accessPointAlias = "tranportEp_src_ID_113_1";
                break;
        }
        return accessPointAlias;
    }

    public void addCustomer() throws IOException {
        String globalCustomerId = intentProperties.getGlobalCustomerId();
        Response<JSONObject> queryCustomerResponse = intentAaiClient.queryCustomer(globalCustomerId).execute();
        if (queryCustomerResponse.isSuccessful()) {
            return;
        }
        String subscriberName = intentProperties.getSubscriberName();
        String subscriberType = intentProperties.getSubscriberType();
        Map<String, Object> params = new HashMap<>();
        params.put("global-customer-id", globalCustomerId);
        params.put("subscriber-name", subscriberName);
        params.put("subscriber-type", subscriberType);
        okhttp3.RequestBody requestBody = okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
        intentAaiClient.addCustomer(globalCustomerId, requestBody).execute();
    }

    @Override
    public IntentInstance createIntentInstance(Object body,String businessInstanceId, String businessInstance, String type) {
        IntentInstance instance = new IntentInstance();
        if (IntentConstant.MODEL_TYPE_CCVPN.equals(type)) {
            assembleIntentInstanceFormCCVPNInfo(instance, body);
        }
        else if (IntentConstant.MODEL_TYPE_5GS.equals(type)) {
            assembleIntentInstanceFormSliceInfo(instance, body);
        }
        instance.setIntentSource(type);
        instance.setBusinessInstanceId(businessInstanceId);
        instance.setBusinessInstance(businessInstance);
        Session session = getSession();
        Transaction tx = null;
        try{
            tx = session.beginTransaction();
            session.save(instance);
            tx.commit();
            return instance;
        } catch (Exception e) {
            if (tx != null) {
                tx.rollback();
            }
            logger.error("createIntentInstance Details:" + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }

    private IntentInstance assembleIntentInstanceFormCCVPNInfo(IntentInstance instance, Object body) {
        JSONObject jsonObject = new JSONObject((Map) body);
        String intent_content = jsonObject.getString("intentContent");
        jsonObject.remove("intentContent");
        instance.setIntentConfig(jsonObject.toJSONString());
        instance.setIntentContent(intent_content);
        instance.setIntentName(jsonObject.getString("name"));
        return instance;
    }

    private IntentInstance assembleIntentInstanceFormSliceInfo(IntentInstance instance, Object body) {
        if(body instanceof Map){
            Map map = (Map) body;
            JSONObject jsonObject = new JSONObject(map);
            JSONObject slicingOrderInfo = jsonObject.getJSONObject("slicing_order_info");
            String intent_content = slicingOrderInfo.getString("intentContent");
            slicingOrderInfo.remove("intentContent");
            instance.setIntentConfig(slicingOrderInfo.toJSONString());
            instance.setIntentContent(intent_content);
            instance.setIntentName(slicingOrderInfo.getString("name"));
            return instance;
        }
        return new IntentInstance();
    }


    @Override
    public void deleteIntent(int id) {
        Transaction tx = null;
        Session session = getSession();
        try {
            IntentInstance intentInstance = (IntentInstance)session.createQuery("from IntentInstance where id = :id")
                    .setParameter("id", id).uniqueResult();
            if (IntentConstant.MODEL_TYPE_CCVPN.equals(intentInstance.getIntentSource())) {
                deleteIntentInstance(intentInstance.getBusinessInstanceId());
            } else {
                resourceMgtService.terminateSlicingService(intentInstance.getBusinessInstanceId());
            }


            tx = session.beginTransaction();
            session.delete(intentInstance);
            tx.commit();
            logger.info("delete IntentInstance OK, id=" + intentInstance.getId());
        } catch (Exception e) {
            if(tx!=null){
                tx.rollback();
            }
            logger.error("delete IntentInstance occur exception:"+e);

        } finally {
            session.close();
        }
    }

    @Override
    public void verifyIntent(int id) {
        Session session = getSession();
        IntentInstance instance = new IntentInstance();
        try {
            String hql = "from IntentInstance where id = :id";
            Query query = session.createQuery(hql).setParameter("id", id);
            instance = (IntentInstance) query.uniqueResult();

        } catch (Exception e) {
            logger.error("verifyIntentInstance error. Details:" + e.getMessage());
        } finally {
            session.close();
        }
    }

    @Override
    public Page<IntentInstance> getIntentInstanceList(int currentPage, int pageSize) {
        Page<IntentInstance> page = new Page<IntentInstance>();
        int allRow = getIntentInstanceAllCount();
        int offset = page.countOffset(currentPage, pageSize);
        Session session = getSession();
        try{
            String hql = "from IntentInstance order by id";
            Query query = session.createQuery(hql);
            query.setFirstResult(offset);
            query.setMaxResults(pageSize);
            List<IntentInstance> list= query.list();
            page.setPageNo(currentPage);
            page.setPageSize(pageSize);
            page.setTotalRecords(allRow);
            page.setList(list);
            return page;
        } catch (Exception e) {
            logger.error("exception occurred while performing IntentInstanceServiceImpl getIntentInstanceList. Details:" + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }

    @Override
    public ServiceResult createSlicingServiceWithIntent(Object slicingOrderBody) {

        SlicingOrder slicingOrder = JSONObject.parseObject(JSONObject.toJSONString(slicingOrderBody), SlicingOrder.class);
        ServiceResult serviceResult = slicingService.createSlicingService(slicingOrder);
        ServiceCreateResult createResult = (ServiceCreateResult) serviceResult.getResult_body();
        try {
            saveSlicingServiceToAAI(createResult.getService_id(), createResult.getOperation_id(), slicingOrder);
        } catch (IOException e) {
            logger.error("save 5g slice to AAI fail!");
            throw new RuntimeException("save 5g slice to AAI fail!", e);
        }
        createIntentInstance(slicingOrderBody,createResult.getService_id(), slicingOrder.getSlicing_order_info().getName(), IntentConstant.MODEL_TYPE_5GS);
        return serviceResult;
    }

    @Override
    public int updateCCVPNInstance(CCVPNInstance instance) {
        Session session = getSession();
        Transaction tx = null;
        try{
            if (null == instance){
                logger.error("instance is null!");
                return 0;
            }
            instance.setResourceInstanceId("cll-"+instance.getInstanceId());

            tx = session.beginTransaction();
            CCVPNInstance ccvpnInstance = (CCVPNInstance) session.createQuery(
                    "from CCVPNInstance where deleteState = 0 and instanceId = :instanceId")
                    .setParameter("instanceId", instance.getInstanceId())
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE).uniqueResult();
            ccvpnInstance.setAccessPointOneBandWidth(instance.getAccessPointOneBandWidth());
            saveIntentInstanceToAAI(IntentConstant.INTENT_INSTANCE_ID_PREFIX + "-" + ccvpnInstance.getInstanceId(), ccvpnInstance);

            session.update(ccvpnInstance);
            tx.commit();
            return 1;
        } catch (Exception e) {
            if (tx != null) {
                tx.rollback();
            }
            logger.error("Details:" + e.getMessage());
            return 0;
        } finally {
            session.close();
        }
    }

    public int getIntentInstanceAllCount() {
        Session session = getSession();
        try{
            String count="select count(*) from IntentInstance";
            Query query = session.createQuery(count);
            long q=(long)query.uniqueResult();
            return (int)q;
        } catch (Exception e) {
            logger.error("exception occurred while performing IntentInstanceServiceImpl getAllCount. Details:" + e.getMessage());
            return -1;
        } finally {
            session.close();
        }
    }

    public void addSubscription() throws IOException {
        String globalCustomerId = intentProperties.getGlobalCustomerId();
        String serviceType = intentProperties.getServiceType();
        Response<JSONObject> querySubscription = intentAaiClient.querySubscription(globalCustomerId, serviceType).execute();
        if (querySubscription.isSuccessful()) {
            return;
        }
        Map<String, Object> params = new HashMap<>();
        params.put("service-type", serviceType);
        okhttp3.RequestBody requestBody = okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
        intentAaiClient.addSubscription(globalCustomerId, serviceType, requestBody).execute();
    }

    public Properties getProperties() throws IOException {
        String slicingPath = System.getProperty("user.dir") + File.separator + "config" + File.separator + "ccvpn.properties";
        Properties environment = new Properties();
        InputStream inputStream = new FileInputStream(new File(slicingPath));
        environment.load(inputStream);
        return environment;
    }


    public void saveIntentInstanceToAAI(String serviceInstanceId, CCVPNInstance instance) throws IOException {
        addCustomer();
        addSubscription();
        String globalCustomerId = intentProperties.getGlobalCustomerId();
        String serviceType = intentProperties.getServiceType();
        String resourceVersion = null;
        if (serviceInstanceId != null) {
            Response<JSONObject> queryServiceInstance = intentAaiClient.queryServiceInstance(globalCustomerId, serviceType, serviceInstanceId).execute();
            if (queryServiceInstance.isSuccessful()) {
                JSONObject body = queryServiceInstance.body();
                resourceVersion  = body.getString("resource-version");
            }
        } else {
            serviceInstanceId = IntentConstant.INTENT_INSTANCE_ID_PREFIX + "-" + instance.getInstanceId();
        }
        JSONObject environmentContext = JSONObject.parseObject(JSONObject.toJSONString(instance));
        environmentContext.put("resourceInstanceId",instance.getResourceInstanceId());

        Map<String, Object> params = new HashMap<>();
        params.put("service-instance-id", serviceInstanceId);
        params.put("service-instance-name", instance.getName());
        params.put("service-type", IntentConstant.MODEL_TYPE_CCVPN);
        params.put("environment-context", environmentContext.toJSONString());
        params.put("service-instance-location-id", instance.getResourceInstanceId());
        params.put("bandwidth-total", instance.getAccessPointOneBandWidth());
        params.put("data-owner", IntentConstant.INTENT_INSTANCE_DATA_OWNER);
        if (resourceVersion != null) {
            params.put("resource-version",resourceVersion);
        }
        okhttp3.RequestBody requestBody = okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
        intentAaiClient.saveServiceInstance(globalCustomerId,serviceType,serviceInstanceId,requestBody).execute();

    }
    public void deleteIntentInstanceToAAI(String serviceInstanceId) throws IOException {
        addCustomer();
        addSubscription();
        String globalCustomerId = intentProperties.getGlobalCustomerId();
        String serviceType = intentProperties.getServiceType();
        if (serviceInstanceId == null) {
            return;
        }
        Response<JSONObject> queryServiceInstance = intentAaiClient.queryServiceInstance(globalCustomerId, serviceType, serviceInstanceId).execute();
        if (queryServiceInstance.isSuccessful()) {
            JSONObject body = queryServiceInstance.body();
            String resourceVersion  = body.getString("resource-version");
            intentAaiClient.deleteServiceInstance(globalCustomerId,serviceType,serviceInstanceId,resourceVersion).execute();
        }
    }

    @Override
    public void saveSlicingServiceToAAI(String serviceId, String operationId, SlicingOrder slicingOrder) throws IOException {
        addCustomer();
        addSubscription();
        String globalCustomerId = intentProperties.getGlobalCustomerId();
        String serviceType = intentProperties.getServiceType();
        SlicingOrderDetail slicingOrderInfo = slicingOrder.getSlicing_order_info();
        JSONObject environmentContext = JSONObject.parseObject(JSONObject.toJSONString(slicingOrderInfo));

        Map<String, Object> params = new HashMap<>();
        params.put("service-instance-id", serviceId);
        params.put("service-instance-name", slicingOrderInfo.getName());
        params.put("service-type", IntentConstant.MODEL_TYPE_5GS);
        params.put("environment-context", environmentContext.toJSONString());
        params.put("service-operation-id", operationId);
        params.put("data-rate-uplink", slicingOrderInfo.getExpDataRateUL());
        params.put("data-rate-downlink", slicingOrderInfo.getExpDataRateDL());
        params.put("latency", slicingOrderInfo.getLatency());
        params.put("max-number-of-ues", slicingOrderInfo.getMaxNumberofUEs());
        params.put("mobility", slicingOrderInfo.getUEMobilityLevel());
        params.put("resource-sharing-level", slicingOrderInfo.getResourceSharingLevel());
        params.put("data-owner", IntentConstant.INTENT_INSTANCE_DATA_OWNER);
        okhttp3.RequestBody requestBody = okhttp3.RequestBody.create(okhttp3.MediaType.parse("application/json"), JSON.toJSONString(params));
        intentAaiClient.saveServiceInstance(globalCustomerId,serviceType,serviceId,requestBody).execute();
    }

    @Override
    public void exportIntentContent(HttpServletResponse response) {
        Session session = getSession();
        try{
            String hql = "select i.intentContent from IntentInstance i order by id";
            Query<String> query = session.createQuery(hql, String.class);
            query.setMaxResults(1000);
            List<String> intentContents = query.getResultList();
            ExportUtil.exportExcel(response,"intentContent",intentContents);
        } catch (Exception e) {
            logger.error("An exception occurred with exportIntentContent. Details:" + e.getMessage());
        } finally {
            session.close();
        }
    }

}
