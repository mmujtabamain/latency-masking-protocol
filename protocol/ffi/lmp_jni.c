#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include "lmp_abi.h"

#define LMP_CLASS(name) Java_com_mmujtabamain_lmpmc_natives_NativeLmp_##name

static void* as_void(jlong handle) { return (void*)(intptr_t)handle; }
static jlong as_jlong(void* handle) { return (jlong)(intptr_t)handle; }

static int read_config(JNIEnv* env, jlongArray arr, lmp_config* cfg) {
	if (!arr) return 0;
	if ((*env)->GetArrayLength(env, arr) < 13) return 0;
	jlong v[13];
	(*env)->GetLongArrayRegion(env, arr, 0, 13, v);
	cfg->outgoing_cap = (int32_t)v[0];
	cfg->incoming_cap = (int32_t)v[1];
	cfg->physical_cap = (int32_t)v[2];
	cfg->probe_budget = (int32_t)v[3];
	cfg->enter_saving = (int64_t)v[4];
	cfg->probe_timeout = (int64_t)v[5];
	cfg->probe_spacing = (int64_t)v[6];
	cfg->stale_measurement = (int64_t)v[7];
	cfg->lease = (int64_t)v[8];
	cfg->lease_renew = (int64_t)v[9];
	cfg->idle_demote = (int64_t)v[10];
	cfg->expiry = (int64_t)v[11];
	cfg->operation_expiry = (int64_t)v[12];
	return 1;
}

static jint query_long_rows(JNIEnv* env, jlongArray out, int words,
	int32_t (*call)(void*, int64_t*, int32_t, int32_t*), void* handle) {
	if (!out) return LMP_INVALID_ARGUMENT;
	jsize len = (*env)->GetArrayLength(env, out);
	if (len <= 0 || len % words != 0) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t rows = 0;
	int32_t status = call(handle, (int64_t*)ptr, (int32_t)(len / words), &rows);
	(*env)->ReleaseLongArrayElements(env, out, ptr, 0);
	if (status == LMP_OK) return (jint)rows;
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(abiVersion)(JNIEnv* env, jclass cls) {
	(void)env; (void)cls;
	return (jint)lmp_abi_version();
}

JNIEXPORT jlong JNICALL LMP_CLASS(createClient)(JNIEnv* env, jclass cls, jlongArray cfgArr, jint mode, jint peerPort) {
	(void)cls;
	lmp_config cfg;
	if (!read_config(env, cfgArr, &cfg)) return 0;
	lmp_client* handle = NULL;
	if (lmp_client_create(&cfg, mode, peerPort, &handle) != LMP_OK) return 0;
	return as_jlong(handle);
}

JNIEXPORT jlong JNICALL LMP_CLASS(createServer)(JNIEnv* env, jclass cls, jlongArray cfgArr, jlong run) {
	(void)cls;
	lmp_config cfg;
	if (!read_config(env, cfgArr, &cfg)) return 0;
	lmp_server* handle = NULL;
	if (lmp_server_create(&cfg, (uint64_t)run, &handle) != LMP_OK) return 0;
	return as_jlong(handle);
}

JNIEXPORT void JNICALL LMP_CLASS(destroyClient)(JNIEnv* env, jclass cls, jlong handle) {
	(void)env; (void)cls;
	lmp_client_destroy(as_void(handle));
}

JNIEXPORT void JNICALL LMP_CLASS(destroyServer)(JNIEnv* env, jclass cls, jlong handle) {
	(void)env; (void)cls;
	lmp_server_destroy(as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(clientStart)(JNIEnv* env, jclass cls, jlong handle) {
	(void)env; (void)cls;
	return (jint)lmp_client_start(as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(clientSetMode)(JNIEnv* env, jclass cls, jlong handle, jint mode, jint peerPort, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_set_mode(as_void(handle), mode, peerPort, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientSetRtt)(JNIEnv* env, jclass cls, jlong handle, jlong rtt, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_set_rtt(as_void(handle), rtt, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientService)(JNIEnv* env, jclass cls, jlong handle, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_service(as_void(handle), now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientReceive)(JNIEnv* env, jclass cls, jlong handle, jint conn, jint channel,
	jbyteArray bytes, jint length, jlong now) {
	(void)cls;
	if (!bytes || length < 0 || length > (*env)->GetArrayLength(env, bytes)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, bytes, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_client_receive(as_void(handle), conn, channel, (uint8_t*)ptr, length, now);
	(*env)->ReleaseByteArrayElements(env, bytes, ptr, JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPeerOpened)(JNIEnv* env, jclass cls, jlong handle, jint link,
	jlong pair, jint ipv4, jint port, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_peer_opened(as_void(handle), link, (uint64_t)pair, (uint32_t)ipv4, (uint16_t)port, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPeerClosed)(JNIEnv* env, jclass cls, jlong handle, jint link, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_peer_closed(as_void(handle), link, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientNextDial)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < 4) return LMP_INVALID_ARGUMENT;
	uint64_t pair = 0, partner = 0;
	uint32_t ipv4 = 0;
	uint16_t port = 0;
	int32_t status = lmp_client_next_dial(as_void(handle), &pair, &ipv4, &port, &partner);
	if (status == 1) {
		jlong vals[4] = {(jlong)pair, (jlong)ipv4, (jlong)port, (jlong)partner};
		(*env)->SetLongArrayRegion(env, out, 0, 4, vals);
	}
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientNextHangup)(JNIEnv* env, jclass cls, jlong handle) {
	(void)env; (void)cls;
	return (jint)lmp_client_next_hangup(as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPollOut)(JNIEnv* env, jclass cls, jlong handle, jintArray meta, jbyteArray buffer) {
	(void)cls;
	if (!meta || !buffer || (*env)->GetArrayLength(env, meta) < 2) return LMP_INVALID_ARGUMENT;
	jbyte* buf = (*env)->GetByteArrayElements(env, buffer, NULL);
	if (!buf) return LMP_INTERNAL;
	int32_t conn = 0, channel = 0, length = 0;
	int32_t status = lmp_client_poll_out(as_void(handle), &conn, &channel, (uint8_t*)buf,
		(int32_t)(*env)->GetArrayLength(env, buffer), &length);
	(*env)->ReleaseByteArrayElements(env, buffer, buf, 0);
	if (status == 1) {
		jint m[2] = {conn, channel};
		(*env)->SetIntArrayRegion(env, meta, 0, 2, m);
		return length;
	}
	if (status == 0) {
		jint m[2] = {0, 0};
		(*env)->SetIntArrayRegion(env, meta, 0, 2, m);
		return 0;
	}
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPollEvent)(JNIEnv* env, jclass cls, jlong handle, jlongArray meta, jbyteArray payload) {
	(void)cls;
	if (!meta || (*env)->GetArrayLength(env, meta) < LMP_EVENT_META_WORDS || !payload) return LMP_INVALID_ARGUMENT;
	jlong* metaPtr = (*env)->GetLongArrayElements(env, meta, NULL);
	jbyte* buf = (*env)->GetByteArrayElements(env, payload, NULL);
	if (!metaPtr || !buf) {
		if (metaPtr) (*env)->ReleaseLongArrayElements(env, meta, metaPtr, JNI_ABORT);
		if (buf) (*env)->ReleaseByteArrayElements(env, payload, buf, JNI_ABORT);
		return LMP_INTERNAL;
	}
	int32_t length = 0;
	int32_t status = lmp_client_poll_event(as_void(handle), (int64_t*)metaPtr, LMP_EVENT_META_WORDS, (uint8_t*)buf,
		(int32_t)(*env)->GetArrayLength(env, payload), &length);
	(*env)->ReleaseLongArrayElements(env, meta, metaPtr, status == 1 ? 0 : JNI_ABORT);
	(*env)->ReleaseByteArrayElements(env, payload, buf, status == 1 ? 0 : JNI_ABORT);
	if (status == 1) return 1;
	if (status == 0) return 0;
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientState)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_CLIENT_STATE_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_client_state(as_void(handle), (int64_t*)ptr, (int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == LMP_OK ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jlong JNICALL LMP_CLASS(clientRecentLead)(JNIEnv* env, jclass cls, jlong handle, jlong now) {
	(void)env; (void)cls;
	return (jlong)lmp_client_recent_lead(as_void(handle), now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientSubmitOperation)(JNIEnv* env, jclass cls, jlong handle, jbyteArray payload,
	jint length, jlong now, jlongArray outSequence) {
	(void)cls;
	if (!payload || !outSequence || (*env)->GetArrayLength(env, outSequence) < 1) return LMP_INVALID_ARGUMENT;
	if (length < 0 || length > (*env)->GetArrayLength(env, payload)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, payload, NULL);
	if (!ptr) return LMP_INTERNAL;
	uint64_t seq = 0;
	int32_t status = lmp_client_submit_operation(as_void(handle), (uint8_t*)ptr, length, now, &seq);
	(*env)->ReleaseByteArrayElements(env, payload, ptr, JNI_ABORT);
	jlong value = (jlong)seq;
	(*env)->SetLongArrayRegion(env, outSequence, 0, 1, &value);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublishCovered)(JNIEnv* env, jclass cls, jlong handle, jlong stream,
	jlong newest, jbyteArray element, jint length, jlong now, jintArray outSent) {
	(void)cls;
	if (!element || !outSent || (*env)->GetArrayLength(env, outSent) < 1) return LMP_INVALID_ARGUMENT;
	if (length < 0 || length > (*env)->GetArrayLength(env, element)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, element, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t sent = 0;
	int32_t status = lmp_client_publish_covered(as_void(handle), (uint64_t)stream, (uint64_t)newest,
		(uint8_t*)ptr, length, now, &sent);
	(*env)->ReleaseByteArrayElements(env, element, ptr, JNI_ABORT);
	(*env)->SetIntArrayRegion(env, outSent, 0, 1, &sent);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPreviewCovered)(JNIEnv* env, jclass cls, jlong handle, jlong stream,
	jlong group, jlong newest, jint element, jbyteArray payload, jint length, jintArray outSent) {
	(void)cls;
	if (!payload || !outSent || (*env)->GetArrayLength(env, outSent) < 1) return LMP_INVALID_ARGUMENT;
	if (length < 0 || length > (*env)->GetArrayLength(env, payload)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, payload, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t sent = 0;
	int32_t status = lmp_client_preview_covered(as_void(handle), (uint64_t)stream, (uint64_t)group,
		(uint64_t)newest, element, (uint8_t*)ptr, length, &sent);
	(*env)->ReleaseByteArrayElements(env, payload, ptr, JNI_ABORT);
	(*env)->SetIntArrayRegion(env, outSent, 0, 1, &sent);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientCoveredCheckpoint)(JNIEnv* env, jclass cls, jlong handle, jlong stream,
	jlong publisher, jlong coverage, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_client_covered_checkpoint(as_void(handle), (uint64_t)stream, (uint64_t)publisher,
		(uint64_t)coverage, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPlayerOf)(JNIEnv* env, jclass cls, jlong handle, jlong session) {
	(void)env; (void)cls;
	return (jint)lmp_client_player_of(as_void(handle), (uint64_t)session);
}

JNIEXPORT jlong JNICALL LMP_CLASS(clientSessionOf)(JNIEnv* env, jclass cls, jlong handle, jint player) {
	(void)env; (void)cls;
	return (jlong)lmp_client_session_of(as_void(handle), player);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublisherCount)(JNIEnv* env, jclass cls, jlong handle, jlong stream) {
	(void)env; (void)cls;
	return (jint)lmp_client_publisher_count(as_void(handle), (uint64_t)stream);
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublisherInfo)(JNIEnv* env, jclass cls, jlong handle, jlong stream, jint index, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_PUBLISHER_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_client_publisher_info(as_void(handle), (uint64_t)stream, index, (int64_t*)ptr,
		(int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == 1 ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublisherInfoBySession)(JNIEnv* env, jclass cls, jlong handle,
	jlong stream, jlong session, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_PUBLISHER_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_client_publisher_info_by_session(as_void(handle), (uint64_t)stream, (uint64_t)session,
		(int64_t*)ptr, (int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == 1 ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublisherLatest)(JNIEnv* env, jclass cls, jlong handle, jlong stream,
	jlong session, jlong now, jbyteArray buffer, jlongArray outSequence, jintArray outLength) {
	(void)cls;
	if (!buffer || !outSequence || !outLength || (*env)->GetArrayLength(env, outSequence) < 1 ||
		(*env)->GetArrayLength(env, outLength) < 1) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, buffer, NULL);
	if (!ptr) return LMP_INTERNAL;
	uint64_t seq = 0;
	int32_t length = 0;
	int32_t status = lmp_client_publisher_latest(as_void(handle), (uint64_t)stream, (uint64_t)session, now,
		(uint8_t*)ptr, (int32_t)(*env)->GetArrayLength(env, buffer), &seq, &length);
	(*env)->ReleaseByteArrayElements(env, buffer, ptr, status == 1 ? 0 : JNI_ABORT);
	jlong s = (jlong)seq;
	(*env)->SetLongArrayRegion(env, outSequence, 0, 1, &s);
	(*env)->SetIntArrayRegion(env, outLength, 0, 1, &length);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientPublisherElement)(JNIEnv* env, jclass cls, jlong handle, jlong stream,
	jlong session, jlong sequence, jbyteArray buffer, jintArray outLength) {
	(void)cls;
	if (!buffer || !outLength || (*env)->GetArrayLength(env, outLength) < 1) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, buffer, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t length = 0;
	int32_t status = lmp_client_publisher_element(as_void(handle), (uint64_t)stream, (uint64_t)session,
		(uint64_t)sequence, (uint8_t*)ptr, (int32_t)(*env)->GetArrayLength(env, buffer), &length);
	(*env)->ReleaseByteArrayElements(env, buffer, ptr, status == 1 ? 0 : JNI_ABORT);
	(*env)->SetIntArrayRegion(env, outLength, 0, 1, &length);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(clientStreams)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_STREAM_WORDS, lmp_client_streams, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(clientGrants)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_CLIENT_GRANT_WORDS, lmp_client_grants, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(clientLinks)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_CLIENT_LINK_WORDS, lmp_client_links, as_void(handle));
}

JNIEXPORT jlong JNICALL LMP_CLASS(serverConnect)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jint player, jint ipv4, jint port) {
	(void)env; (void)cls;
	return (jlong)lmp_server_connect(as_void(handle), conn, player, (uint32_t)ipv4, (uint16_t)port);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverDisconnect)(JNIEnv* env, jclass cls, jlong handle, jint conn, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_server_disconnect(as_void(handle), conn, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverReceive)(JNIEnv* env, jclass cls, jlong handle, jint conn, jint channel,
	jbyteArray bytes, jint length, jlong now) {
	(void)cls;
	if (!bytes || length < 0 || length > (*env)->GetArrayLength(env, bytes)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, bytes, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_server_receive(as_void(handle), conn, channel, (uint8_t*)ptr, length, now);
	(*env)->ReleaseByteArrayElements(env, bytes, ptr, JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverInterest)(JNIEnv* env, jclass cls, jlong handle, jint publisher,
	jint subscriber, jboolean on, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_server_interest(as_void(handle), publisher, subscriber, on ? 1 : 0, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverIntroduce)(JNIEnv* env, jclass cls, jlong handle, jint publisher,
	jint subscriber, jlong group, jlong now, jlongArray outPair) {
	(void)cls;
	if (!outPair || (*env)->GetArrayLength(env, outPair) < 1) return LMP_INVALID_ARGUMENT;
	uint64_t pair = 0;
	int32_t status = lmp_server_introduce(as_void(handle), publisher, subscriber, (uint64_t)group, now, &pair);
	jlong value = (jlong)pair;
	(*env)->SetLongArrayRegion(env, outPair, 0, 1, &value);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverGrant)(JNIEnv* env, jclass cls, jlong handle, jint publisher,
	jint subscriber, jlong group, jlong now, jlongArray outGrant) {
	(void)cls;
	if (!outGrant || (*env)->GetArrayLength(env, outGrant) < 1) return LMP_INVALID_ARGUMENT;
	uint64_t grant = 0;
	int32_t status = lmp_server_grant(as_void(handle), publisher, subscriber, (uint64_t)group, now, &grant);
	jlong value = (jlong)grant;
	(*env)->SetLongArrayRegion(env, outGrant, 0, 1, &value);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverRevoke)(JNIEnv* env, jclass cls, jlong handle, jlong grant, jint reason) {
	(void)env; (void)cls;
	return (jint)lmp_server_revoke(as_void(handle), (uint64_t)grant, reason);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverRenewGrant)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong grant, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_server_renew_grant(as_void(handle), conn, (uint64_t)grant, now);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverMovePublication)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong stream, jlong fromGroup, jlong toGroup, jlong now, jlongArray outGeneration) {
	(void)cls;
	if (!outGeneration || (*env)->GetArrayLength(env, outGeneration) < 1) return LMP_INVALID_ARGUMENT;
	uint64_t generation = 0;
	int32_t status = lmp_server_move_publication(as_void(handle), conn, (uint64_t)stream,
		(uint64_t)fromGroup, (uint64_t)toGroup, now, &generation);
	jlong value = (jlong)generation;
	(*env)->SetLongArrayRegion(env, outGeneration, 0, 1, &value);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverOpen)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jint kind, jlongArray outOperation) {
	(void)cls;
	if (!outOperation || (*env)->GetArrayLength(env, outOperation) < 1) return LMP_INVALID_ARGUMENT;
	uint64_t op = 0;
	int32_t status = lmp_server_open(as_void(handle), conn, kind, &op);
	jlong value = (jlong)op;
	(*env)->SetLongArrayRegion(env, outOperation, 0, 1, &value);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverDecide)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong operation, jboolean accept) {
	(void)env; (void)cls;
	return (jint)lmp_server_decide(as_void(handle), conn, (uint64_t)operation, accept ? 1 : 0);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverComplete)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong operation) {
	(void)env; (void)cls;
	return (jint)lmp_server_complete(as_void(handle), conn, (uint64_t)operation);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverCoverageStream)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong stream, jlong sequence) {
	(void)env; (void)cls;
	return (jint)lmp_server_coverage_stream(as_void(handle), conn, (uint64_t)stream, (uint64_t)sequence);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverRelayStream)(JNIEnv* env, jclass cls, jlong handle, jint conn,
	jlong stream, jlong sequence, jbyteArray element, jint length) {
	(void)cls;
	if (!element || length < 0 || length > (*env)->GetArrayLength(env, element)) return LMP_INVALID_ARGUMENT;
	jbyte* ptr = (*env)->GetByteArrayElements(env, element, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_server_relay_stream(as_void(handle), conn, (uint64_t)stream, (uint64_t)sequence,
		(uint8_t*)ptr, length);
	(*env)->ReleaseByteArrayElements(env, element, ptr, JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverSetTiming)(JNIEnv* env, jclass cls, jlong handle, jlong serverWait,
	jlong processingDelay) {
	(void)env; (void)cls;
	return (jint)lmp_server_set_timing(as_void(handle), serverWait, processingDelay);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverAdvertiseTiming)(JNIEnv* env, jclass cls, jlong handle) {
	(void)env; (void)cls;
	return (jint)lmp_server_advertise_timing(as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(serverSetRelay)(JNIEnv* env, jclass cls, jlong handle, jboolean on) {
	(void)env; (void)cls;
	return (jint)lmp_server_set_relay(as_void(handle), on ? 1 : 0);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverSetPaused)(JNIEnv* env, jclass cls, jlong handle, jboolean on) {
	(void)env; (void)cls;
	return (jint)lmp_server_set_paused(as_void(handle), on ? 1 : 0);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverService)(JNIEnv* env, jclass cls, jlong handle, jlong now) {
	(void)env; (void)cls;
	return (jint)lmp_server_service(as_void(handle), now);
}

JNIEXPORT jint JNICALL LMP_CLASS(serverPollOut)(JNIEnv* env, jclass cls, jlong handle, jintArray meta, jbyteArray buffer) {
	(void)cls;
	if (!meta || !buffer || (*env)->GetArrayLength(env, meta) < 2) return LMP_INVALID_ARGUMENT;
	jbyte* buf = (*env)->GetByteArrayElements(env, buffer, NULL);
	if (!buf) return LMP_INTERNAL;
	int32_t conn = 0, channel = 0, length = 0;
	int32_t status = lmp_server_poll_out(as_void(handle), &conn, &channel, (uint8_t*)buf,
		(int32_t)(*env)->GetArrayLength(env, buffer), &length);
	(*env)->ReleaseByteArrayElements(env, buffer, buf, 0);
	if (status == 1) {
		jint m[2] = {conn, channel};
		(*env)->SetIntArrayRegion(env, meta, 0, 2, m);
		return length;
	}
	if (status == 0) {
		jint m[2] = {0, 0};
		(*env)->SetIntArrayRegion(env, meta, 0, 2, m);
		return 0;
	}
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverState)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_SERVER_STATE_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_server_state(as_void(handle), (int64_t*)ptr, (int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == LMP_OK ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverMetrics)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_SERVER_METRIC_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_server_metrics(as_void(handle), (int64_t*)ptr, (int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == LMP_OK ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverSessions)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_SESSION_WORDS, lmp_server_sessions, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(serverSession)(JNIEnv* env, jclass cls, jlong handle, jint conn, jlongArray out) {
	(void)cls;
	if (!out || (*env)->GetArrayLength(env, out) < LMP_SESSION_WORDS) return LMP_INVALID_ARGUMENT;
	jlong* ptr = (*env)->GetLongArrayElements(env, out, NULL);
	if (!ptr) return LMP_INTERNAL;
	int32_t status = lmp_server_session(as_void(handle), conn, (int64_t*)ptr,
		(int32_t)(*env)->GetArrayLength(env, out));
	(*env)->ReleaseLongArrayElements(env, out, ptr, status == 1 ? 0 : JNI_ABORT);
	return (jint)status;
}

JNIEXPORT jint JNICALL LMP_CLASS(serverGrants)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_GRANT_WORDS, lmp_server_grants, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(serverMembers)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_MEMBER_WORDS, lmp_server_members, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(serverGroups)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_GROUP_WORDS, lmp_server_groups, as_void(handle));
}

JNIEXPORT jint JNICALL LMP_CLASS(serverMeasurements)(JNIEnv* env, jclass cls, jlong handle, jlongArray out) {
	(void)cls;
	return query_long_rows(env, out, LMP_MEASUREMENT_WORDS, lmp_server_measurements, as_void(handle));
}
