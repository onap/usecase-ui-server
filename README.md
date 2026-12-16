Copyright 2017-2021 CMCC Corporation.

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

        http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.

## Upgrading the server container

If you mount a volume at `/home/uui/upload` for model uploads, mount the same
volume at `/app/upload` when upgrading to the Temurin image. Ensure the container
user (`65534:65534`) can write to the volume.

## Confirmed CCVPN deletion

Use `DELETE /api/usecaseui-server/v1/intent/deleteIntentInstance/confirmed`
with `instanceId` to start or resume teardown. A pending response carries an
`attempt` value to pass on status polls. Only `deleted` or `already-absent`
confirms completion.

Deploy the companion SO change to all Camunda and RequestDB adapter replicas
before upgrading the SO API handler. Deploy this UUI version after the SO API
handler rollout completes. UUI polls the SO operation
by resource ID and operation ID and waits for its `finished` result before
cleaning up the UUI inventory. Both DELETE routes keep the same request ID
and use the same durable teardown state. A scheduled task resumes pending
teardowns, including those started by callers of the asynchronous legacy route.

UUI can replay the same request ID within the first hour when the operation
is unavailable. SO schedules at most one workflow for that ID. Keep the SO
request and dispatch records longer than the replay window. If the operation
is unavailable after the window, reconcile the SO resource and request ID
before clearing the UUI deletion state. Provision new CCVPN
instances with new IDs and reconcile any existing duplicate IDs before deletion.
