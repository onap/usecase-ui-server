#!/bin/sh
#
# Copyright 2016-2017 ZTE Corporation.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

cd "$(dirname "$0")/.." || exit 1

if [ -n "${MAX_RAM_PERCENTAGE:-}" ]; then
    set -- "-XX:MaxRAMPercentage=$MAX_RAM_PERCENTAGE"
else
    set -- -Xms50m -Xmx128m
fi

java=java
if [ -n "${JAVA_HOME:-}" ]; then
    java="$JAVA_HOME/bin/java"
fi

# Keep word splitting for the space-separated Spring arguments supplied by the chart.
exec "$java" "$@" -jar usecase-ui-server.jar ${SPRING_OPTS:-}
