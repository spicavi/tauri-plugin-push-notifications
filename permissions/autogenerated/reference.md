## Default Permission

Default permissions for the push-notifications plugin.

#### Granted Permissions

- Permission reads and the OS permission prompt (`is_permission_granted`,
  `request_permission`).
- Push registration (`register_for_push`) — returns the device token.
- Notification events (`register_listener`, `remove_listener`,
  `start_notification_events`).
- Local scheduled notifications (`schedule_local`, `cancel_local`,
  `get_pending_local`) — OS-local reminders, no server involved.
- Permission details and OS settings (`permission_status`,
  `open_notification_settings`) and the app badge (`set_badge_count`).
- Live activities (`start_live_activity`, `update_live_activity`,
  `end_live_activity`, `get_live_activities`).

Note: these are Tauri IPC permissions. Delivery is additionally gated by the
OS notification permission — nothing arrives unless the user granted the
system prompt.

#### This default permission set includes the following:

- `allow-is-permission-granted`
- `allow-request-permission`
- `allow-register-for-push`
- `allow-start-notification-events`
- `allow-register-listener`
- `allow-remove-listener`
- `allow-schedule-local`
- `allow-cancel-local`
- `allow-get-pending-local`
- `allow-permission-status`
- `allow-open-notification-settings`
- `allow-set-badge-count`
- `allow-start-live-activity`
- `allow-update-live-activity`
- `allow-end-live-activity`
- `allow-get-live-activities`

## Permission Table

<table>
<tr>
<th>Identifier</th>
<th>Description</th>
</tr>


<tr>
<td>

`push-notifications:allow-cancel-local`

</td>
<td>

Enables the cancel_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-cancel-local`

</td>
<td>

Denies the cancel_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-end-live-activity`

</td>
<td>

Enables the end_live_activity command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-end-live-activity`

</td>
<td>

Denies the end_live_activity command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-get-live-activities`

</td>
<td>

Enables the get_live_activities command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-get-live-activities`

</td>
<td>

Denies the get_live_activities command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-get-pending-local`

</td>
<td>

Enables the get_pending_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-get-pending-local`

</td>
<td>

Denies the get_pending_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-is-permission-granted`

</td>
<td>

Enables the is_permission_granted command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-is-permission-granted`

</td>
<td>

Denies the is_permission_granted command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-open-notification-settings`

</td>
<td>

Enables the open_notification_settings command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-open-notification-settings`

</td>
<td>

Denies the open_notification_settings command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-permission-status`

</td>
<td>

Enables the permission_status command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-permission-status`

</td>
<td>

Denies the permission_status command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-register-for-push`

</td>
<td>

Enables the register_for_push command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-register-for-push`

</td>
<td>

Denies the register_for_push command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-register-listener`

</td>
<td>

Enables the register_listener command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-register-listener`

</td>
<td>

Denies the register_listener command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-remove-listener`

</td>
<td>

Enables the remove_listener command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-remove-listener`

</td>
<td>

Denies the remove_listener command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-request-permission`

</td>
<td>

Enables the request_permission command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-request-permission`

</td>
<td>

Denies the request_permission command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-schedule-local`

</td>
<td>

Enables the schedule_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-schedule-local`

</td>
<td>

Denies the schedule_local command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-set-badge-count`

</td>
<td>

Enables the set_badge_count command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-set-badge-count`

</td>
<td>

Denies the set_badge_count command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-start-live-activity`

</td>
<td>

Enables the start_live_activity command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-start-live-activity`

</td>
<td>

Denies the start_live_activity command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-start-notification-events`

</td>
<td>

Enables the start_notification_events command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-start-notification-events`

</td>
<td>

Denies the start_notification_events command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:allow-update-live-activity`

</td>
<td>

Enables the update_live_activity command without any pre-configured scope.

</td>
</tr>

<tr>
<td>

`push-notifications:deny-update-live-activity`

</td>
<td>

Denies the update_live_activity command without any pre-configured scope.

</td>
</tr>
</table>
