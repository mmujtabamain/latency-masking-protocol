#ifndef LMP_ABI_H
#define LMP_ABI_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LMP_ABI_VERSION 2

/* Status codes returned across the flat C ABI. */
enum lmp_status {
	LMP_OK = 0,
	LMP_INVALID_ARGUMENT = -1,
	LMP_INVALID_HANDLE = -2,
	LMP_INVALID_ENUM = -3,
	LMP_TOO_LARGE = -4,
	LMP_NOT_READY = -5,
	LMP_UNAUTHORIZED = -6,
	LMP_BACKPRESSURE = -7,
	LMP_UNSUPPORTED = -8,
	LMP_NOT_FOUND = -9,
	LMP_BUFFER_TOO_SMALL = -10,
	LMP_ABI_MISMATCH = -11,
	LMP_INTERNAL = -12
};

/* Wire and direct-preview profile constants. */
#define LMP_MOVEMENT_STREAM 1u
#define LMP_OPERATION_STREAM 2u
#define LMP_BLOCK_STREAM 3u
#define LMP_STATUS_STREAM 4u
#define LMP_MOVEMENT_ELEMENT 40
#define LMP_BLOCK_ELEMENT 12
#define LMP_STATUS_ELEMENT 123
#define LMP_MAX_OPERATION 64
#define LMP_MAX_ELEMENT 127
#define LMP_PACKET_CEILING 1200
#define LMP_UPSTREAM 0
#define LMP_MODE_RELAY 1
#define LMP_MODE_PEERS 2
#define LMP_MODE_MESH 4
#define LMP_MODE_RANDOM 8
#define LMP_MODE_OPERATIONS 16
#define LMP_PRESENT_OPERATIONS 2
#define LMP_ROLE_PUBLISH 1
#define LMP_ROLE_SUBSCRIBE 2
#define LMP_OUTCOME_ACCEPTED 0
#define LMP_OUTCOME_TRANSFORMED 1
#define LMP_OUTCOME_REJECTED 2

#define LMP_EVENT_PREVIEW 0
#define LMP_EVENT_DELIVER 1
#define LMP_EVENT_REJECT 2
#define LMP_EVENT_EXPIRE 3
#define LMP_EVENT_DISCARD 4
#define LMP_EVENT_CHECKPOINT 5
#define LMP_EVENT_BASELINE 6
#define LMP_EVENT_GAP 7

#define LMP_EVENT_META_WORDS 12
#define LMP_EV_TYPE 0
#define LMP_EV_FLAGS 1
#define LMP_EV_STREAM 2
#define LMP_EV_SESSION 3
#define LMP_EV_SEQUENCE 4
#define LMP_EV_REVISION 5
#define LMP_EV_OUTCOME 6
#define LMP_EV_MATCHED 7
#define LMP_EV_CHANGED 8
#define LMP_EV_LEAD 9
#define LMP_EV_PAYLOAD_LEN 10
#define LMP_EV_ELEMENT 11

#define LMP_CLIENT_STATE_WORDS 50
#define LMP_CS_SESSION 0
#define LMP_CS_PLAYER 1
#define LMP_CS_WELCOMED 2
#define LMP_CS_MODE 3
#define LMP_CS_PEER_PORT 4
#define LMP_CS_SERVER_RTT 5
#define LMP_CS_OPERATIONS_OFFERED 6
#define LMP_CS_OPERATIONS_PENDING 7
#define LMP_CS_PUBLISHED 8
#define LMP_CS_PREVIEWS_SENT 9
#define LMP_CS_PREVIEWS_DROPPED 10
#define LMP_CS_PEER_INVALID 11
#define LMP_CS_UPSTREAM_INVALID 12
#define LMP_CS_UNAUTHORIZED_PREVIEWS 13
#define LMP_CS_BACKPRESSURE 14
#define LMP_CS_RELAYED_RECEIVED 15
#define LMP_CS_RESYNCS 16
#define LMP_CS_STALE_PREVIEWS 17
#define LMP_CS_TRANSFERS 18
#define LMP_CS_TRANSFER_OFF_SUM 19
#define LMP_CS_TRANSFER_OFF_COUNT 20
#define LMP_CS_TRANSFER_OFF_MAX 21
#define LMP_CS_PROBE_SUCCESSES 22
#define LMP_CS_PROBE_FAILURES 23
#define LMP_CS_HELLOS_REJECTED 24
#define LMP_CS_REFUSED_CONNECTIONS 25
#define LMP_CS_COVERAGE_RECEIVED 26
#define LMP_CS_OPS_SHOWN 27
#define LMP_CS_OPS_DUPLICATES 28
#define LMP_CS_OPS_LATE 29
#define LMP_CS_OPS_DROPPED 30
#define LMP_CS_OPS_ACCEPTED 31
#define LMP_CS_OPS_REJECTED 32
#define LMP_CS_OPS_EXPIRED 33
#define LMP_CS_OPS_COMPLETED 34
#define LMP_CS_OUTBOX_PENDING 35
#define LMP_CS_OUTBOX_DROPPED 36
#define LMP_CS_EVENTS_DROPPED 37
#define LMP_CS_LINK_COUNT 38
#define LMP_CS_GRANT_COUNT 39
#define LMP_CS_SERVER_WAIT 40
#define LMP_CS_PROCESSING_DELAY 41
#define LMP_CS_RECENT_LEAD 42
#define LMP_CS_OPERATION_SEQUENCE 43
#define LMP_CS_LEAD_SUM 44
#define LMP_CS_LEAD_COUNT 45
#define LMP_CS_PREVIEWS_RECEIVED 46
#define LMP_CS_COVERED_DUPLICATES 47
#define LMP_CS_COVERED_LATE 48
#define LMP_CS_COVERED_EXPIRED 49

#define LMP_SERVER_STATE_WORDS 8
#define LMP_SS_SERVER_WAIT 0
#define LMP_SS_PROCESSING_DELAY 1
#define LMP_SS_RELAY_ENABLED 2
#define LMP_SS_PAUSED 3
#define LMP_SS_OUTBOX_PENDING 4
#define LMP_SS_OUTBOX_DROPPED 5
#define LMP_SS_SESSION_COUNT 6
#define LMP_SS_GRANT_COUNT 7

#define LMP_SERVER_METRIC_WORDS 14
#define LMP_SM_SUBMISSIONS 0
#define LMP_SM_ACCEPTED 1
#define LMP_SM_TRANSFORMED 2
#define LMP_SM_REJECTED 3
#define LMP_SM_REPEATS 4
#define LMP_SM_RESYNCS 5
#define LMP_SM_INVALID 6
#define LMP_SM_RELAYED 7
#define LMP_SM_GRANTS 8
#define LMP_SM_REVOCATIONS 9
#define LMP_SM_TRANSFERS 10
#define LMP_SM_INTRODUCTIONS 11
#define LMP_SM_DECLINED 12
#define LMP_SM_COVERAGE 13

#define LMP_SESSION_WORDS 14
#define LMP_SES_CONN 0
#define LMP_SES_PLAYER 1
#define LMP_SES_ID 2
#define LMP_SES_MODE 3
#define LMP_SES_PEER_PORT 4
#define LMP_SES_HELLO 5
#define LMP_SES_OPERATIONS 6
#define LMP_SES_PEERS 7
#define LMP_SES_RTT 8
#define LMP_SES_OUTGOING_CAP 9
#define LMP_SES_INCOMING_CAP 10
#define LMP_SES_PHYSICAL_CAP 11
#define LMP_SES_OPERATIONS_OFFERED 12
#define LMP_SES_PRESENT 13

#define LMP_GRANT_WORDS 7
#define LMP_GR_ID 0
#define LMP_GR_PUBLISHER_CONN 1
#define LMP_GR_SUBSCRIBER_CONN 2
#define LMP_GR_GROUP 3
#define LMP_GR_LEASE_UNTIL 4
#define LMP_GR_PUBLISHER_SESSION 5
#define LMP_GR_SUBSCRIBER_SESSION 6

#define LMP_MEMBER_WORDS 5
#define LMP_ME_SESSION 0
#define LMP_ME_CONN 1
#define LMP_ME_GROUP 2
#define LMP_ME_ROLE 3
#define LMP_ME_GENERATION 4

#define LMP_GROUP_WORDS 3
#define LMP_GRP_ID 0
#define LMP_GRP_PUBLISHERS 1
#define LMP_GRP_SUBSCRIBERS 2

#define LMP_MEASUREMENT_WORDS 6
#define LMP_MS_PAIR 0
#define LMP_MS_A_CONN 1
#define LMP_MS_B_CONN 2
#define LMP_MS_RTT 3
#define LMP_MS_OK 4
#define LMP_MS_EXPIRES 5

#define LMP_PUBLISHER_WORDS 4
#define LMP_PUB_SESSION 0
#define LMP_PUB_COVERAGE 1
#define LMP_PUB_NEWEST 2
#define LMP_PUB_LAST_RELAYED 3

#define LMP_CLIENT_GRANT_WORDS 6
#define LMP_CG_ID 0
#define LMP_CG_PUBLISHER 1
#define LMP_CG_SUBSCRIBER 2
#define LMP_CG_GROUP 3
#define LMP_CG_LEASE_UNTIL 4
#define LMP_CG_LAST_PREVIEW 5

#define LMP_CLIENT_LINK_WORDS 7
#define LMP_CL_CONN 0
#define LMP_CL_SESSION 1
#define LMP_CL_PAIR 2
#define LMP_CL_READY 3
#define LMP_CL_OUTBOUND 4
#define LMP_CL_RTT 5
#define LMP_CL_LAST_USED 6

#define LMP_STREAM_WORDS 5
#define LMP_ST_STREAM 0
#define LMP_ST_POLICY 1
#define LMP_ST_PAYLOAD_BOUND 2
#define LMP_ST_ELEMENT 3
#define LMP_ST_PUBLISHERS 4

typedef struct lmp_config {
	int32_t outgoing_cap;
	int32_t incoming_cap;
	int32_t physical_cap;
	int32_t probe_budget;
	int64_t enter_saving;
	int64_t probe_timeout;
	int64_t probe_spacing;
	int64_t stale_measurement;
	int64_t lease;
	int64_t lease_renew;
	int64_t idle_demote;
	int64_t expiry;
	int64_t operation_expiry;
} lmp_config;

typedef void lmp_client;
typedef void lmp_server;

int32_t lmp_abi_version(void);

int32_t lmp_client_create(const lmp_config* config, int32_t mode, int32_t peer_port, lmp_client** out);
void lmp_client_destroy(lmp_client* handle);
int32_t lmp_client_start(lmp_client* handle);
int32_t lmp_client_set_mode(lmp_client* handle, int32_t mode, int32_t peer_port, int64_t now);
int32_t lmp_client_set_rtt(lmp_client* handle, int64_t rtt, int64_t now);
int32_t lmp_client_service(lmp_client* handle, int64_t now);
int32_t lmp_client_receive(lmp_client* handle, int32_t conn, int32_t channel, const uint8_t* bytes, int32_t length, int64_t now);
int32_t lmp_client_peer_opened(lmp_client* handle, int32_t link, uint64_t pair, uint32_t ipv4, uint16_t port, int64_t now);
int32_t lmp_client_peer_closed(lmp_client* handle, int32_t link, int64_t now);
int32_t lmp_client_next_dial(lmp_client* handle, uint64_t* pair, uint32_t* ipv4, uint16_t* port, uint64_t* partner);
int32_t lmp_client_next_hangup(lmp_client* handle);
int32_t lmp_client_poll_out(lmp_client* handle, int32_t* conn, int32_t* channel, uint8_t* buffer, int32_t capacity, int32_t* out_length);
int32_t lmp_client_poll_event(lmp_client* handle, int64_t* meta, int32_t meta_words, uint8_t* payload, int32_t capacity, int32_t* out_length);
int32_t lmp_client_state(lmp_client* handle, int64_t* out, int32_t words);
int32_t lmp_client_submit_operation(lmp_client* handle, const uint8_t* payload, int32_t length, int64_t now, uint64_t* out_sequence);
int32_t lmp_client_publish_covered(lmp_client* handle, uint64_t stream, uint64_t newest, const uint8_t* element, int32_t length, int64_t now, int32_t* out_sent);
int32_t lmp_client_preview_covered(lmp_client* handle, uint64_t stream, uint64_t group, uint64_t newest, int32_t element, const uint8_t* payload, int32_t length, int32_t* out_sent);
int32_t lmp_client_covered_checkpoint(lmp_client* handle, uint64_t stream, uint64_t publisher, uint64_t coverage, int64_t now);
int32_t lmp_client_player_of(lmp_client* handle, uint64_t session);
uint64_t lmp_client_session_of(lmp_client* handle, int32_t player);
int32_t lmp_client_publisher_count(lmp_client* handle, uint64_t stream);
int32_t lmp_client_publisher_info(lmp_client* handle, uint64_t stream, int32_t index, int64_t* out, int32_t words);
int32_t lmp_client_publisher_info_by_session(lmp_client* handle, uint64_t stream, uint64_t session, int64_t* out, int32_t words);
int32_t lmp_client_publisher_latest(lmp_client* handle, uint64_t stream, uint64_t session, int64_t now, uint8_t* buffer, int32_t capacity, uint64_t* out_sequence, int32_t* out_length);
int32_t lmp_client_publisher_element(lmp_client* handle, uint64_t stream, uint64_t session, uint64_t sequence, uint8_t* buffer, int32_t capacity, int32_t* out_length);
int32_t lmp_client_streams(lmp_client* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_client_grants(lmp_client* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_client_links(lmp_client* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int64_t lmp_client_recent_lead(lmp_client* handle, int64_t now);

int32_t lmp_server_create(const lmp_config* config, uint64_t run, lmp_server** out);
void lmp_server_destroy(lmp_server* handle);
uint64_t lmp_server_connect(lmp_server* handle, int32_t conn, int32_t player, uint32_t ipv4, uint16_t port);
int32_t lmp_server_disconnect(lmp_server* handle, int32_t conn, int64_t now);
int32_t lmp_server_receive(lmp_server* handle, int32_t conn, int32_t channel, const uint8_t* bytes, int32_t length, int64_t now);
int32_t lmp_server_interest(lmp_server* handle, int32_t publisher_conn, int32_t subscriber_conn, int32_t on, int64_t now);
int32_t lmp_server_introduce(lmp_server* handle, int32_t publisher_conn, int32_t subscriber_conn, uint64_t group, int64_t now, uint64_t* out_pair);
int32_t lmp_server_grant(lmp_server* handle, int32_t publisher_conn, int32_t subscriber_conn, uint64_t group, int64_t now, uint64_t* out_grant);
int32_t lmp_server_revoke(lmp_server* handle, uint64_t grant, int32_t reason);
int32_t lmp_server_renew_grant(lmp_server* handle, int32_t conn, uint64_t grant, int64_t now);
int32_t lmp_server_move_publication(lmp_server* handle, int32_t conn, uint64_t stream, uint64_t from_group, uint64_t to_group, int64_t now, uint64_t* out_generation);
int32_t lmp_server_open(lmp_server* handle, int32_t conn, int32_t kind, uint64_t* out_operation);
int32_t lmp_server_decide(lmp_server* handle, int32_t conn, uint64_t operation, int32_t accept);
int32_t lmp_server_complete(lmp_server* handle, int32_t conn, uint64_t operation);
int32_t lmp_server_coverage_stream(lmp_server* handle, int32_t conn, uint64_t stream, uint64_t sequence);
int32_t lmp_server_relay_stream(lmp_server* handle, int32_t conn, uint64_t stream, uint64_t sequence, const uint8_t* element, int32_t length);
int32_t lmp_server_set_timing(lmp_server* handle, int64_t server_wait, int64_t processing_delay);
int32_t lmp_server_advertise_timing(lmp_server* handle);
int32_t lmp_server_set_relay(lmp_server* handle, int32_t on);
int32_t lmp_server_set_paused(lmp_server* handle, int32_t on);
int32_t lmp_server_service(lmp_server* handle, int64_t now);
int32_t lmp_server_poll_out(lmp_server* handle, int32_t* conn, int32_t* channel, uint8_t* buffer, int32_t capacity, int32_t* out_length);
int32_t lmp_server_state(lmp_server* handle, int64_t* out, int32_t words);
int32_t lmp_server_metrics(lmp_server* handle, int64_t* out, int32_t words);
int32_t lmp_server_sessions(lmp_server* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_server_session(lmp_server* handle, int32_t conn, int64_t* out, int32_t words);
int32_t lmp_server_grants(lmp_server* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_server_members(lmp_server* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_server_groups(lmp_server* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);
int32_t lmp_server_measurements(lmp_server* handle, int64_t* out, int32_t max_rows, int32_t* out_rows);

#ifdef __cplusplus
}
#endif

#endif
