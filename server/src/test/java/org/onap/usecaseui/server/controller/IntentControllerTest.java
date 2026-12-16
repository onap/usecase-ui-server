/*
 * Copyright (C) 2021 CTC, Inc. and others. All rights reserved.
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
package org.onap.usecaseui.server.controller;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.onap.usecaseui.server.bean.HttpResponseResult;
import org.onap.usecaseui.server.bean.intent.CCVPNInstance;
import org.onap.usecaseui.server.bean.intent.IntentModel;
import org.onap.usecaseui.server.constant.IntentConstant;
import org.onap.usecaseui.server.service.intent.IntentInstanceService;
import org.onap.usecaseui.server.service.intent.impl.IntentServiceImpl;
import org.onap.usecaseui.server.util.HttpUtil;
import org.onap.usecaseui.server.util.Page;
import org.onap.usecaseui.server.util.UploadFileUtil;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import jakarta.annotation.Resource;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class IntentControllerTest {

    public IntentControllerTest(){}

    @InjectMocks
    private IntentController intentController;

    @Mock
    @Resource(name = "IntentService")
    private IntentServiceImpl intentService;

    @InjectMocks
    private IntentServiceImpl intentService1;

    @Mock
    private IntentInstanceService intentInstanceService;

    @Mock
    private SessionFactory sessionFactory;
    @Mock
    private Session session;

    @Before
    public void before() throws IllegalAccessException {
        ReflectionTestUtils.setField(intentController, "intentService", intentService);
        ReflectionTestUtils.setField(intentController, "intentInstanceService", intentInstanceService);
        ReflectionTestUtils.setField(intentService1, "entityManagerFactory", sessionFactory);
    }

    @Test
    public void uploadModelTest() throws Exception {
        MultipartFile file=Mockito.mock(MultipartFile.class);
        Mockito.when(file.getOriginalFilename()).thenReturn("filename.zip");
        IntentController spy = Mockito.spy(intentController);
        File dest=Mockito.mock(File.class);
        Mockito.doReturn(dest).when(spy).newFile(anyString());
        File parent=Mockito.mock(File.class);
        when(dest.getParentFile()).thenReturn(parent);
        when(parent.mkdirs()).thenReturn(true);
        doNothing().when(file).transferTo(dest);
        when(dest.length()).thenReturn(1024L);
        try (MockedStatic<UploadFileUtil> upload = Mockito.mockStatic(UploadFileUtil.class)) {
            upload.when(() -> UploadFileUtil.formUpload(anyString(), isNull(), anyMap(), isNull()))
                .thenReturn("ok");
            when(intentService.addModel(any(IntentModel.class))).thenReturn("1");
            assertEquals(spy.uploadModel(file, "5gs"), "1");
            String filePath = Path.of("upload", "filename.zip").toAbsolutePath().toString();
            Mockito.verify(intentService).addModel(Mockito.argThat(model -> filePath.equals(model.getFilePath())));
            upload.verify(() -> UploadFileUtil.formUpload(anyString(), isNull(),
                    eq(Map.of("file", filePath)), isNull()));
        }
    }
    @Test
    public void uploadModelTestThrowError() throws Exception {
        MultipartFile file=Mockito.mock(MultipartFile.class);
        Mockito.when(file.getOriginalFilename()).thenReturn("filename.zip");
        IntentController spy = Mockito.spy(intentController);
        File dest=Mockito.mock(File.class);
        Mockito.doReturn(dest).when(spy).newFile(anyString());
        File parent=Mockito.mock(File.class);
        when(dest.getParentFile()).thenReturn(parent);
        when(parent.mkdirs()).thenReturn(true);
        doThrow(new RuntimeException()).when(file).transferTo(dest);

        assertEquals(spy.uploadModel(file, "5gs"), "0");

    }


    @Test
    public void activeModelTest() {
        IntentModel model = new IntentModel();
        String path = "path";
        String modelId = "1";
        when(intentService.activeModel(anyString())).thenReturn(model);
        when(intentService.activeModelFile(model)).thenReturn(path);

        HttpResponseResult mock = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendPostRequestByJson(anyString(), any(), anyString())).thenReturn(mock);
            assertEquals(intentController.activeModel(modelId), "1");
        }
    }

    @Test
    public void deleteModelTest() throws Exception {
        String modelId = "1";
        IntentModel model = new IntentModel();
        model.setModelName("filename.zip");
        model.setFilePath("/home/uui/upload/filename.zip");
        when(intentService.getModel(eq(modelId))).thenReturn(model);
        when(intentService.deleteModel(anyString())).thenReturn("1");

        File file=Mockito.mock(File.class);
        IntentController spy = Mockito.spy(intentController);
        Mockito.doReturn(file).when(spy).newFile(anyString());
        Mockito.when(file.exists()).thenReturn(true);
        Mockito.when(file.delete()).thenReturn(true);

        HttpResponseResult mock = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendGetRequest(anyString(), anyMap())).thenReturn(mock);
            when(mock.getResultContent()).thenReturn("{}");

            assertEquals(spy.deleteModel(modelId), "1");
            Mockito.verify(spy).newFile(Path.of("upload", "filename.zip").toAbsolutePath().toString());
        }
    }

    @Test
    public void deleteModelCleansUpNlpWhenLocalArchiveIsMissing() {
        String modelId = "1";
        String fileName = "legacy-model.zip";
        IntentModel model = new IntentModel();
        model.setModelName(fileName);
        model.setFilePath("/home/uui/upload/" + fileName);
        when(intentService.getModel(modelId)).thenReturn(model);
        when(intentService.deleteModel(modelId)).thenReturn("1");

        String currentPath = Path.of("upload", fileName).toAbsolutePath().toString();
        File archive = Mockito.mock(File.class);
        IntentController spy = Mockito.spy(intentController);
        Mockito.doReturn(archive).when(spy).newFile(currentPath);
        when(archive.exists()).thenReturn(false);

        String nlpDeleteUrl = IntentConstant.NLP_FILE_URL_BASE + "/deleteFile/" + fileName;
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendGetRequest(eq(nlpDeleteUrl), anyMap()))
                    .thenReturn(new HttpResponseResult(200, "ok"));

            assertEquals("1", spy.deleteModel(modelId));

            http.verify(() -> HttpUtil.sendGetRequest(eq(nlpDeleteUrl), anyMap()));
            Mockito.verify(intentService).deleteModel(modelId);
        }
    }

    @Test
    public void predictTest() throws ParseException {
        Map<String,Object> body = new HashMap<>();
        body.put("text", "text");
        body.put("modelType", "5gs");
        String respContent = "";
        HttpResponseResult mock = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendPostRequestByJson(anyString(), anyMap(), anyString()))
                .thenReturn(mock);
            when(mock.getResultContent()).thenReturn("{'Area':'chengnan'}");
            when(intentService.calcFieldValue(anyString(), anyString()))
                .thenReturn("Beijing Changping District Chengnan Street");
            when(intentService.getActiveModelType()).thenReturn("5gs");
            Map<String, Object> predict = intentController.predict(body);
            JSONObject jsonObject = new JSONObject(predict);

            assertEquals(jsonObject.getString("coverageArea"), "Beijing Changping District Chengnan Street");
        }
    }

    @Test
    public void unifyPredict_5gs_Test() throws ParseException {
        Map<String,Object> body = new HashMap<>();
        body.put("text", "Service");
        String respContent = "";
        when(intentService.getModelTypeByIntentText(anyString())).thenReturn("5gs");
        when(intentService.getActiveModelType()).thenReturn("5gs");

        HttpResponseResult mock = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendPostRequestByJson(anyString(), anyMap(), anyString()))
                .thenReturn(mock);
            when(mock.getResultContent()).thenReturn("{'Area':'chengnan'}");
            when(intentService.calcFieldValue(anyString(), anyString()))
                .thenReturn("Beijing Changping District Chengnan Street");
            Map<String, Object> predict = intentController.unifyPredict(body);
            JSONObject jsonObject = new JSONObject(predict);

            assertEquals(jsonObject.getString("type"), "5gs");
            assertEquals(jsonObject.getJSONObject("formData").getString("coverageArea"),
                "Beijing Changping District Chengnan Street");
        }
    }
    @Test
    public void unifyPredict_ccvpn_Test() throws ParseException {
        Map<String,Object> body = new HashMap<>();
        body.put("text", "I need create a Cloud Leased Line, I need a line from Access two to Cloud one, 20Gbps");
        String respContent = "";
        when(intentService.getModelTypeByIntentText(anyString())).thenReturn("ccvpn");
        when(intentService.getActiveModelType()).thenReturn("ccvpn");

        HttpResponseResult mock = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendPostRequestByJson(anyString(), anyMap(), anyString()))
                .thenReturn(mock);
            when(mock.getResultContent()).thenReturn("{'access point':'','cloud point':'','bandwidth':''}");
            when(intentInstanceService.formatAccessPoint(anyString())).thenReturn("");
            when(intentInstanceService.formatCloudPoint(anyString())).thenReturn("");
            Map<String, Object> predict = intentController.unifyPredict(body);
            JSONObject jsonObject = new JSONObject(predict);


            assertEquals(jsonObject.getString("type"), "ccvpn");
            Assert.assertNotNull(
                jsonObject.getJSONObject("formData").getJSONObject("accessPointOne").getString("name"));
            Assert.assertNotNull(jsonObject.getJSONObject("formData").getString("cloudPointName"));
        }
    }

    @Test
    public void getInstanceId() {
        assertEquals(intentController.getInstanceId().containsKey("instanceId"), true);
    }
    @Test
    public void getInstanceList() {
        Map<String, Object> body = new HashMap<>();

        body.put("currentPage",1);
        body.put("pageSize",2);
        Page<CCVPNInstance> page = new Page<>();
        CCVPNInstance ccvpnInstance = new CCVPNInstance();
        ccvpnInstance.setAccessPointOneName("xx");
        ccvpnInstance.setCloudPointName("bb");
        page.setList(List.of(ccvpnInstance));
        Mockito.when(intentInstanceService.queryIntentInstance(null,1,2)).thenReturn(page);
        Assert.assertNotNull(intentController.getInstanceList(body));
    }
    @Test
    public void createIntentInstance() throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("instanceId","instanceId");
        body.put("name","name");
        body.put("lineNum","lineNum");
        body.put("cloudPointName","cloudPointName");
        Map<String, Object> accessPointOne = new HashMap<>();
        accessPointOne.put("name","name");
        accessPointOne.put("bandwidth","1");
        body.put("accessPointOne",accessPointOne);
        Mockito.when(intentInstanceService.createCCVPNInstance(any())).thenReturn(1);
        assertEquals(intentController.createCCVPNInstance(body), "OK");
    }
    @Test
    public void getFinishedInstanceInfo() {
        List<CCVPNInstance> instanceList = new ArrayList<>();
        CCVPNInstance instance = new CCVPNInstance();
        instance.setInstanceId("instanceId");
        instance.setName("name");
        instanceList.add(instance);
        Mockito.when(intentInstanceService.getFinishedInstanceInfo()).thenReturn(instanceList);
        assertEquals(((List)intentController.getFinishedInstanceInfo()).size(), 1);
    }
    @Test
    public void deleteIntentInstance() {
        Map<String, Object> body = new HashMap<>();
        body.put("instanceId", "instanceId");
        Mockito.doNothing().when(intentInstanceService).deleteIntentInstance(anyString());
        assertEquals(intentController.deleteIntentInstance("instanceId"), "ok");
    }
    @Test
    public void activeIntentInstance() {
        Map<String, Object> body = new HashMap<>();
        body.put("instanceId", "instanceId");
        Mockito.doNothing().when(intentInstanceService).activeIntentInstance(anyString());
        assertEquals(intentController.activeIntentInstance(body), "ok");
    }
    @Test
    public void invalidIntentInstance() {
        Map<String, Object> body = new HashMap<>();
        body.put("instanceId", "instanceId");
        Mockito.doNothing().when(intentInstanceService).invalidIntentInstance(anyString());
        assertEquals(intentController.invalidIntentInstance(body), "ok");
    }
    @Test
    public void queryInstancePerformanceData() {
        Map<String, Object> body = new HashMap<>();
        body.put("instanceId", "instanceId");
        Mockito.when(intentInstanceService.queryInstancePerformanceData(anyString())).thenReturn(body);
        assertEquals(intentController.queryInstancePerformanceData(body), body);
    }
    @Test
    public void queryAccessNodeInfoTest() throws IOException {
        Mockito.when(intentInstanceService.queryAccessNodeInfo()).thenReturn("ok");
        assertEquals(intentController.queryAccessNodeInfo(), "ok");
    }

    @Test
    public void getInstanceStatusTest() {
        Map<String, Object> body = new HashMap<>();
        List<String> ids = new ArrayList<>();
        ids.add("1");
        ids.add("2");
        ids.add("3");
        body.put("ids", ids);
        when(intentInstanceService.getInstanceStatus(any(JSONArray.class))).thenReturn(new JSONObject());
        assertTrue(intentController.getInstanceStatus(body) instanceof JSONObject);
    }
    @Test
    public void loadTest() {
        HttpResponseResult result = Mockito.mock(HttpResponseResult.class);
        try (MockedStatic<HttpUtil> http = Mockito.mockStatic(HttpUtil.class)) {
            http.when(() -> HttpUtil.sendPostRequestByJson(anyString(), any(), anyString())).thenReturn(result);
            Mockito.when(result.getResultContent()).thenReturn("{\"Status\":\"OK\"}");
            assertEquals(intentService1.load("filename"), "OK");
        }
    }
}
