import asyncio
import unittest
from contextlib import aclosing
from types import SimpleNamespace
from unittest.mock import Mock, patch

import httpx
from langchain_core.messages import AIMessageChunk

from twiggy_mcp.chat import ChatRequest, Genie
from twiggy_mcp.config import Settings
from twiggy_mcp.grounded_reply import GroundedReply


class GuardedStreamTest(unittest.IsolatedAsyncioTestCase):
    def events(self, kind, provider, *, progress=False):
        model_factory = Mock(return_value=SimpleNamespace(astream=provider))
        settings = Settings(signing_key=b"x" * 32, gemini_api_key="test-key")
        genie = Genie(settings, Mock(), model_factory=model_factory)

        async def grounded_events(_request, _token, _subject, _usage):
            yield {"type": "_grounded_reply", "reply": GroundedReply(kind, "Describe the tool result.")}

        genie._stream = grounded_events
        request = ChatRequest(message="Show me the result", reportUsage=True, reportProgress=progress)
        return genie.stream(request, "token", "subject"), model_factory

    async def test_recommendation_shows_first_sentence_before_gemini_finishes(self):
        release_suffix = asyncio.Event()
        first_sentence = "Here are a few options from the menu."
        question = "Which dish would you like?"

        async def provider(_messages):
            yield AIMessageChunk(content="Here are a few")
            yield AIMessageChunk(content=" options from the menu.")
            await release_suffix.wait()
            yield AIMessageChunk(content=" " + question, usage_metadata={
                "input_tokens": 20, "output_tokens": 12, "total_tokens": 32,
            })

        stream, model_factory = self.events("recommendation", provider)
        async with aclosing(stream) as events:
            first = await asyncio.wait_for(anext(events), timeout=2)
            self.assertEqual(first, {"type": "text", "text": first_sentence, "source": "gemini"})
            release_suffix.set()
            rest = [event async for event in events]

        self.assertEqual(rest[0], {"type": "text", "text": " " + question, "source": "gemini"})
        self.assertEqual(rest[1], {"type": "usage", "inputTokens": 20, "outputTokens": 12,
                                  "cachedInputTokens": 0, "complete": True, "modelCalls": 1})
        self.assertEqual(len(rest), 2)
        model_factory.assert_called_once()

    async def test_recommendation_streams_both_sentences_before_provider_finishes(self):
        release_provider = asyncio.Event()
        first_sentence = "Here are a few matching dishes."
        question = "Which dish would you like?"

        async def provider(_messages):
            yield AIMessageChunk(content=f"{first_sentence} {question}")
            await release_provider.wait()

        stream, model_factory = self.events("recommendation", provider, progress=True)
        async with aclosing(stream) as events:
            self.assertEqual(await anext(events), {"type": "reply_status", "status": "writing"})
            model_factory.assert_not_called()
            for text in (first_sentence, " " + question):
                event = await asyncio.wait_for(anext(events), timeout=2)
                self.assertEqual(event, {"type": "text", "text": text, "source": "gemini"})
            release_provider.set()
            self.assertEqual([event["type"] async for event in events], ["usage"])

    async def test_bad_suffix_or_timeout_keeps_only_the_validated_sentence(self):
        for timeout in (False, True):
            with self.subTest(timeout=timeout):
                async def provider(_messages):
                    yield AIMessageChunk(content="Here are a few options. ")
                    if timeout:
                        raise httpx.ReadTimeout("provider failed mid-response")
                    yield AIMessageChunk(content="Your order has been placed.")

                stream, model_factory = self.events("recommendation", provider)
                result = [event async for event in stream]
                self.assertEqual(result[0], {"type": "text", "text": "Here are a few options.", "source": "gemini"})
                self.assertEqual([event["type"] for event in result], ["text", "usage"])
                self.assertEqual(result[1]["modelCalls"], 1)
                model_factory.assert_called_once()

    async def test_temporary_failure_before_a_reply_consumes_one_retry(self):
        calls = 0

        async def provider(_messages):
            nonlocal calls
            calls += 1
            if calls == 1:
                raise httpx.ReadTimeout("provider timed out")
            yield AIMessageChunk(content="Here are a few options from the menu.")

        stream, _ = self.events("recommendation", provider)
        with patch("twiggy_mcp.chat.retry_delay", return_value=0) as backoff:
            result = [event async for event in stream]

        backoff.assert_called_once()
        self.assertEqual(calls, 2)
        self.assertEqual(result[0]["text"], "Here are a few options from the menu.")
        self.assertEqual(result[1]["modelCalls"], 2)

    async def test_checkout_preview_buffers_even_a_valid_first_sentence(self):
        wait_for_suffix = asyncio.Event()
        release_suffix = asyncio.Event()
        first_sentence = "Please review your cart and confirm the order."
        second_sentence = "You can review the details above."

        async def provider(_messages):
            yield AIMessageChunk(content=first_sentence + " ")
            wait_for_suffix.set()
            await release_suffix.wait()
            yield AIMessageChunk(content=second_sentence)

        stream, _ = self.events("preview", provider)
        async with aclosing(stream) as events:
            next_event = asyncio.create_task(anext(events))
            try:
                await asyncio.wait_for(wait_for_suffix.wait(), timeout=2)
                self.assertFalse(next_event.done())
            finally:
                release_suffix.set()
                first = await asyncio.wait_for(next_event, timeout=2)
            self.assertEqual(first, {
                "type": "text", "text": first_sentence + " " + second_sentence, "source": "gemini",
            })
            self.assertEqual([event["type"] async for event in events], ["usage"])
