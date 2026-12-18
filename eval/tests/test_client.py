"""Unit tests for HTTP client localhost env-proxy bypass."""

from __future__ import annotations

from typing import Any

import httpx
import pytest

from order_agent_eval.client import McpAdminClient, OrderAgentClient

_PROXY_ENV_VARS = (
    "ALL_PROXY",
    "all_proxy",
    "HTTP_PROXY",
    "http_proxy",
    "HTTPS_PROXY",
    "https_proxy",
)


@pytest.mark.asyncio
@pytest.mark.parametrize("client_cls", [OrderAgentClient, McpAdminClient])
@pytest.mark.parametrize(
    "base_url",
    [
        "http://localhost:8080",
        "http://LOCALHOST:8081/",
        "http://127.0.0.1:8080",
        "http://[::1]:8080",
    ],
)
async def test_localhost_clients_disable_trust_env(
    monkeypatch: pytest.MonkeyPatch,
    client_cls: type[OrderAgentClient] | type[McpAdminClient],
    base_url: str,
) -> None:
    for var in _PROXY_ENV_VARS:
        monkeypatch.delenv(var, raising=False)

    captured: dict[str, Any] = {}
    real_async_client = httpx.AsyncClient

    def spy_async_client(*args: Any, **kwargs: Any) -> httpx.AsyncClient:
        captured.update(kwargs)
        return real_async_client(*args, **kwargs)

    monkeypatch.setattr(httpx, "AsyncClient", spy_async_client)

    async with client_cls(base_url):
        assert captured.get("trust_env") is False


@pytest.mark.asyncio
@pytest.mark.parametrize("client_cls", [OrderAgentClient, McpAdminClient])
@pytest.mark.parametrize(
    "base_url",
    [
        "http://order-agent:8080",
        "https://api.example.com:8443",
        "http://127.0.0.1.example.com:8080",
    ],
)
async def test_non_localhost_clients_keep_trust_env_enabled(
    monkeypatch: pytest.MonkeyPatch,
    client_cls: type[OrderAgentClient] | type[McpAdminClient],
    base_url: str,
) -> None:
    for var in _PROXY_ENV_VARS:
        monkeypatch.delenv(var, raising=False)

    captured: dict[str, Any] = {}
    real_async_client = httpx.AsyncClient

    def spy_async_client(*args: Any, **kwargs: Any) -> httpx.AsyncClient:
        captured.update(kwargs)
        return real_async_client(*args, **kwargs)

    monkeypatch.setattr(httpx, "AsyncClient", spy_async_client)

    async with client_cls(base_url):
        assert captured.get("trust_env") is True


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("client_cls", "base_url"),
    [
        (OrderAgentClient, "http://localhost:8080"),
        (OrderAgentClient, "http://[::1]:8080"),
        (McpAdminClient, "http://127.0.0.1:8081"),
    ],
)
async def test_localhost_clients_ignore_socks_all_proxy_without_socksio(
    monkeypatch: pytest.MonkeyPatch,
    client_cls: type[OrderAgentClient] | type[McpAdminClient],
    base_url: str,
) -> None:
    monkeypatch.setenv("ALL_PROXY", "socks5://127.0.0.1:7897")
    monkeypatch.setenv("all_proxy", "socks5://127.0.0.1:7897")

    async with client_cls(base_url) as client:
        assert client.base_url == base_url.rstrip("/")
