from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import sys

WEBSOCKET_GUID = b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


class Link:
    def __init__(self, upstream: int) -> None:
        self.upstream = upstream
        self.open = True
        self.delay = 0.0
        self.refusals: list[int] = []
        self.pairs: list[dict] = []

    def cut(self) -> None:
        for pair in self.pairs:
            for writer in pair["writers"]:
                writer.transport.abort()

    def command(self, request: dict) -> dict:
        action = request["do"]
        if action in ("up", "down"):
            self.open = action == "up"
            self.delay = 0.0
            self.refusals.clear()
        if action == "refuse":
            self.refusals = [request["code"]] * request["times"]
        if action in ("down", "cut", "refuse"):
            self.cut()
        if action == "silent":
            for pair in self.pairs:
                pair["dead"] = True
        if action == "slow":
            self.delay = request["ms"] / 1000
        return {"refusals": len(self.refusals), "connections": len(self.pairs)}

    async def pump(self, pair: dict, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        while data := await reader.read(65536):
            if self.delay:
                await asyncio.sleep(self.delay)
            if not pair["dead"]:
                writer.write(data)
                await writer.drain()

    async def refuse(self, head: bytes, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        code = self.refusals.pop()
        headers = {key.lower(): value.strip() for key, _, value in
                   (line.partition(b":") for line in head.split(b"\r\n")[1:])}
        accept = base64.b64encode(hashlib.sha1(headers[b"sec-websocket-key"] + WEBSOCKET_GUID).digest())
        writer.write(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                     b"Sec-WebSocket-Accept: " + accept + b"\r\nSec-WebSocket-Protocol: "
                     + headers[b"sec-websocket-protocol"] + b"\r\n\r\n")
        reason = b"refused_by_play"
        writer.write(bytes([0x88, 2 + len(reason)]) + code.to_bytes(2, "big") + reason)
        await writer.drain()
        await asyncio.wait_for(reader.read(1024), 5)

    async def accept(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        pair = {"dead": False, "writers": [writer]}
        self.pairs.append(pair)
        try:
            if not self.open:
                writer.transport.abort()
                return
            head = await reader.readuntil(b"\r\n\r\n")
            if self.refusals and b"\r\nsec-websocket-key:" in head.lower():
                await self.refuse(head, reader, writer)
                return
            up_reader, up_writer = await asyncio.open_connection("127.0.0.1", self.upstream)
            pair["writers"].append(up_writer)
            up_writer.write(head)
            pumps = [asyncio.create_task(self.pump(pair, reader, up_writer)),
                     asyncio.create_task(self.pump(pair, up_reader, writer))]
            await asyncio.wait(pumps, return_when=asyncio.FIRST_COMPLETED)
            if pair["dead"]:
                await pumps[0]
            for pump in pumps:
                pump.cancel()
            await asyncio.gather(*pumps, return_exceptions=True)
        except (OSError, asyncio.IncompleteReadError, asyncio.TimeoutError):
            pass
        finally:
            self.pairs.remove(pair)
            for each in pair["writers"]:
                each.close()

    async def control(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        reply = self.command(json.loads(await reader.readline()))
        writer.write(json.dumps(reply).encode())
        writer.close()


async def main() -> None:
    listen, upstream, control = map(int, sys.argv[1:])
    link = Link(upstream)
    await asyncio.start_server(link.accept, "127.0.0.1", listen)
    await asyncio.start_server(link.control, "127.0.0.1", control)
    await asyncio.Event().wait()


if __name__ == "__main__":
    asyncio.run(main())
