"""Foreground-only mock chat transport for an isolated Android emulator."""
import argparse
import re
import secrets
from http.server import BaseHTTPRequestHandler, HTTPServer

from device import AdbDevice
from scope import ROOT


def serve(serial):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise PermissionError("Requires an explicitly selected emulator")
    adb = AdbDevice(serial=serial, authorized={serial})
    if adb._run(["adb", "-s", serial, "shell", "getprop ro.kernel.qemu"]).strip() != "1":
        raise PermissionError("Cannot verify emulator")
    route = "/" + secrets.token_urlsafe(20)
    page = (ROOT / "mock_chat.html").read_bytes()
    host = "127.0.0.1:18761"

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.path != route or self.headers.get("Host") != host:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(page)))
            self.end_headers()
            self.wfile.write(page)

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        reverse = ["adb", "-s", serial, "reverse"]
        adb._run(reverse + ["--no-rebind", "tcp:18761", f"tcp:{server.server_port}"])
        try:
            print(f"Emulator fixture http://{host}{route}", flush=True)
            print("Ctrl+C stops the server. Browser automation remains blocked.")
            server.serve_forever()
        finally:
            adb._run(reverse + ["--remove", "tcp:18761"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--emulator", required=True)
    try:
        serve(parser.parse_args().emulator)
    except KeyboardInterrupt:
        pass
    except Exception:
        raise SystemExit("Stopped. Check emulator identity, ADB and reverse port availability.")
