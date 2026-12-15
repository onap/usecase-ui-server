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

## Confirmed CCVPN deletion

Use `DELETE /api/usecaseui-server/v1/intent/deleteIntentInstance/confirmed`
with `instanceId` to start or resume teardown. A pending response carries an
`attempt` value to pass on status polls. Only `deleted` or `already-absent`
confirms completion.

UUI keeps the instance ID and latest SO deletion request in its database.
A fresh DELETE can replay the same request ID when SO has no record of it
within the first hour. Keep SO's active request history longer than that
window. If the request is missing after the window, reconcile the SO
resource and request ID before clearing the UUI deletion state. Provision
new CCVPN instances with new instance IDs.
