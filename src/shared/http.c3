module shared::http;

import std::core::string;
import std::io;
import std::net;
import std::net::tcp;
import std::time;

const int MAX_HEADER      = 8192;
const int READ_TIMEOUT_MS = 5000;

struct Request
{
	String method;
	String path;
	String body;
}

struct Response
{
	int status;
	String body;
}

fn bool ascii_starts_with_ci(String value, String prefix)
{
	if (value.len < prefix.len) return false;
	for (sz i = 0; i < prefix.len; i++)
	{
		char a = value[i];
		char b = prefix[i];
		if (a >= 'A' && a <= 'Z') a = (char)(a + 32);
		if (b >= 'A' && b <= 'Z') b = (char)(b + 32);
		if (a != b) return false;
	}
	return true;
}

fn int find_bytes(char* data, int length, String needle, int start = 0)
{
	if (needle.len == 0) return start;
	for (int i = start; i + (int)needle.len <= length; i++)
	{
		bool match = true;
		for (int j = 0; j < (int)needle.len; j++)
		{
			if (data[i + j] != needle[j])
			{
				match = false;
				break;
			}
		}
		if (match) return i;
	}
	return -1;
}

fn int read_more(tcp::TcpSocket* socket, char[] buffer, int length)
{
	if (length >= (int)buffer.len) return -1;
	net::Poll[1] polls = { { .socket = socket.sock, .events = net::PollSubscribe.READ } };
	ulong? ready = net::poll_ms(polls[..], READ_TIMEOUT_MS);
	if (catch err = ready) return -1;
	if (ready == 0) return -1;

	sz? count = socket.read(buffer[length..]);
	if (catch err = count) return -1;
	if (count <= 0) return -1;
	return length + (int)count;
}

fn bool read_headers(tcp::TcpSocket* socket, char[] buffer, int* length, int* header_end)
{
	while (true)
	{
		int end = find_bytes(buffer.ptr, *length, "\r\n\r\n");
		if (end >= 0)
		{
			*header_end = end + 4;
			return true;
		}
		int next = read_more(socket, buffer, *length);
		if (next <= *length) return false;
		*length = next;
	}
}

fn int content_length(char* data, int start, int end)
{
	int cursor = start;
	int length = 0;
	while (cursor < end)
	{
		int line_end = find_bytes(data, end, "\r\n", cursor);
		if (line_end < 0) line_end = end;
		String line = (String)data[cursor:line_end - cursor];
		if (ascii_starts_with_ci(line, "content-length:"))
		{
			String value = line[15..].trim();
			length = value.to_int() ?? -1;
			if (length < 0) return -1;
			break;
		}
		cursor = line_end + 2;
	}
	return length;
}

fn int first_line_end(char* data, int header_end)
{
	int line_end = find_bytes(data, header_end, "\r\n");
	return line_end < 0 ? header_end : line_end;
}

fn bool parse_request_head(String line, Request* request)
{
	String[] parts = line.tsplit(" ", 0, true);
	if (parts.len < 2) return false;
	request.method = parts[0];
	request.path = parts[1];
	int query = (int)(request.path.index_of("?") ?? -1);
	if (query >= 0) request.path = request.path[:query];
	return true;
}

fn bool read_request(tcp::TcpSocket* socket, char[] buffer, Request* request)
{
	int length     = 0;
	int header_end = 0;
	if (!read_headers(socket, buffer, &length, &header_end)) return false;

	int line_end = first_line_end(buffer.ptr, header_end);
	if (line_end <= 0) return false;
	if (!parse_request_head((String)buffer[0:line_end], request)) return false;

	int body_length = content_length(buffer.ptr, line_end + 2, header_end - 2);
	if (body_length < 0) return false;
	if (header_end + body_length > (int)buffer.len) return false;

	while (length < header_end + body_length)
	{
		int next = read_more(socket, buffer, length);
		if (next <= length) return false;
		length = next;
	}
	request.body = (String)buffer[header_end:body_length];
	return true;
}

fn bool read_response(tcp::TcpSocket* socket, char[] buffer, Response* response)
{
	int length     = 0;
	int header_end = 0;
	if (!read_headers(socket, buffer, &length, &header_end)) return false;

	int line_end = first_line_end(buffer.ptr, header_end);
	if (line_end <= 0) return false;
	String[] parts = ((String)buffer[0:line_end]).tsplit(" ", 0, true);
	if (parts.len < 2) return false;
	response.status = parts[1].to_int() ?? -1;
	if (response.status < 0) return false;

	int body_length = content_length(buffer.ptr, line_end + 2, header_end - 2);
	if (body_length < 0) return false;
	if (header_end + body_length > (int)buffer.len) return false;

	while (length < header_end + body_length)
	{
		int next = read_more(socket, buffer, length);
		if (next <= length) return false;
		length = next;
	}
	response.body = (String)buffer[header_end:body_length];
	return true;
}

fn bool write_all(tcp::TcpSocket* socket, String data)
{
	int written = 0;
	while (written < (int)data.len)
	{
		sz? count = socket.write(data[written..]);
		if (catch err = count) return false;
		if (count <= 0) return false;
		written += (int)count;
	}
	return true;
}

fn String reason_for(int status)
{
	switch (status)
	{
		case 200: return "OK";
		case 204: return "No Content";
		case 400: return "Bad Request";
		case 404: return "Not Found";
		case 405: return "Method Not Allowed";
		case 503: return "Service Unavailable";
		default: return "Error";
	}
}

fn bool respond(tcp::TcpSocket* socket, int status, String body)
{
	char[512] header_buffer;
	String header = string::bformat(
		header_buffer[..],
		"HTTP/1.1 %d %s\r\nContent-Type: text/plain\r\nContent-Length: %d\r\nConnection: keep-alive\r\nCache-Control: no-store\r\n\r\n",
		status,
		reason_for(status),
		(int)body.len
	);
	return write_message(socket, header, body);
}

fn bool request(tcp::TcpSocket* socket, String method, String path, String body, char[] buffer, Response* response)
{
	char[512] header_buffer;
	String header = string::bformat(
		header_buffer[..],
		"%s %s HTTP/1.1\r\nHost: localhost\r\nContent-Type: text/plain\r\nContent-Length: %d\r\nConnection: keep-alive\r\n\r\n",
		method,
		path,
		(int)body.len
	);
	if (!write_message(socket, header, body)) return false;
	return read_response(socket, buffer, response);
}

fn bool write_message(tcp::TcpSocket* socket, String header, String body)
{
	if (body.len == 0) return write_all(socket, header);
	@pool()
	{
		return write_all(socket, string::tformat("%s%s", header, body));
	};
}
