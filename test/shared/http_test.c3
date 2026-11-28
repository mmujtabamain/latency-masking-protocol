module test_shared_http;

import shared::http;

fn void request_lines_and_content_length_are_parsed() @test
{
	http::Request request;
	assert(http::parse_request_head("POST /input?ignored=1 HTTP/1.1", &request));
	assert(request.method == "POST");
	assert(request.path == "/input");

	String raw = "POST /input HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n\r\nhello";
	assert(http::content_length(raw.ptr, 0, (int)raw.len) == 5);

	String no_length = "GET /state HTTP/1.1\r\nHost: localhost\r\n\r\n";
	assert(http::content_length(no_length.ptr, 0, (int)no_length.len) == 0);
}
