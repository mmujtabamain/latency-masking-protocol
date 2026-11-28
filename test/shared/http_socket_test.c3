module test_shared_http_socket;

import shared::http;
import std::core::mem;
import std::net::tcp;
import std::thread;

struct ServerArg
{
	tcp::TcpSocket socket;
}

fn int respond_once(void* argument)
{
	@pool_init(mem, 1 << 16)
	{
		ServerArg* arg = (ServerArg*)argument;
		char[4096] buffer;
		http::Request request;
		if (http::read_request(&arg.socket, buffer[..], &request))
		{
			assert(request.method == "POST");
			assert(request.path == "/echo");
			assert(request.body == "hello");
			(void)http::respond(&arg.socket, 200, "pong");
		}
		(void)arg.socket.close();
	};
	return 0;
}

fn void request_and_response_round_trip() @test
{
	tcp::TcpSocketPair pair;
	if (catch err = pair.init()) assert(false);
	defer (void)pair.destroy();

	ServerArg* arg = (ServerArg*)mem::malloc(ServerArg::size);
	arg.socket = pair.recv;

	Thread worker;
	if (catch err = worker.create(&respond_once, arg)) assert(false);

	char[4096] buffer;
	http::Response response;
	assert(http::request(&pair.send, "POST", "/echo", "hello", buffer[..], &response));
	assert(response.status == 200);
	assert(response.body == "pong");

	(void)worker.join();
	mem::free(arg);
}
