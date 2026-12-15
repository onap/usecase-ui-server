-- SPDX-License-Identifier: Apache-2.0

CREATE TABLE service_instance_operations (
    service_instance_id VARCHAR(100) NOT NULL,
    operation_id VARCHAR(100) NOT NULL,
    operation_type VARCHAR(50) NOT NULL,
    operation_progress VARCHAR(50) NOT NULL,
    operation_result VARCHAR(100),
    start_time VARCHAR(100) NOT NULL,
    end_time VARCHAR(100),
    PRIMARY KEY (service_instance_id, operation_id)
);

CREATE TABLE ccvpn_instance (
    id SERIAL PRIMARY KEY,
    instance_id VARCHAR(16),
    job_id VARCHAR(36),
    progress INTEGER,
    status CHAR DEFAULT '0',
    resource_instance_id VARCHAR(36),
    name VARCHAR(255),
    cloud_point_name VARCHAR(255),
    access_point_one_name VARCHAR(255),
    access_point_one_band_width INTEGER,
    line_num VARCHAR(64),
    protect_status INTEGER DEFAULT 0,
    delete_state INTEGER DEFAULT 0,
    protection_cloud_point_name VARCHAR(255),
    protection_type VARCHAR(255)
);

CREATE TABLE intent_instance (
    id SERIAL PRIMARY KEY,
    intent_name VARCHAR(50),
    intent_source INTEGER,
    customer VARCHAR(50),
    intent_content TEXT,
    intent_config TEXT,
    business_instance_id VARCHAR(50),
    business_instance VARCHAR(255)
);

CREATE TABLE intent_model (
    id SERIAL PRIMARY KEY,
    model_name VARCHAR(255),
    file_path VARCHAR(255),
    create_time VARCHAR(255),
    size REAL,
    active INTEGER,
    model_type INTEGER
);
