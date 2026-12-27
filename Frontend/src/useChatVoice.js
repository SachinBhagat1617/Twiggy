import { useCallback, useEffect, useRef, useState } from 'react';

export const DEFAULT_VOICE_LANGUAGE = 'hi-IN';

const recognitionErrors = {
  'not-allowed': 'Microphone permission was denied. Allow access in your browser or type your message.',
  'service-not-allowed': 'Voice input is blocked in this browser. You can still type your message.',
  'audio-capture': 'No microphone was available. Check your microphone or type your message.',
  'language-not-supported': 'Your browser cannot recognise this language. Try another language or type your message.',
  'no-speech': 'No speech was detected. Try again or type your message.',
  network: 'Speech recognition could not connect. Try again or type your message.',
};
const microphoneStartError = 'The microphone could not start. Check your browser settings or type your message.';
const playbackError = 'Your browser could not read this reply aloud.';

function matchingVoice(voices, language) {
  const target = language.toLowerCase();
  const primary = target.split('-')[0];
  return voices.find((voice) => voice.lang.toLowerCase() === target)
    ?? voices.find((voice) => voice.lang.toLowerCase().split('-')[0] === primary);
}

export function useChatVoice() {
  const Recognition = window.SpeechRecognition ?? window.webkitSpeechRecognition;
  const synthesis = window.speechSynthesis;
  const Utterance = window.SpeechSynthesisUtterance;
  const recording = useRef(null);
  const playback = useRef(null);
  const [listening, setListening] = useState(false);
  const [speakingTurn, setSpeakingTurn] = useState(null);
  const [notice, setNotice] = useState('');

  const release = useCallback(() => {
    const activeRecording = recording.current;
    const activePlayback = playback.current;
    recording.current = null;
    playback.current = null;
    activeRecording?.abort();
    if (activePlayback) synthesis.cancel();
  }, [synthesis]);

  useEffect(() => release, [release]);

  const resetVoice = useCallback(() => {
    release();
    setListening(false);
    setSpeakingTurn(null);
    setNotice('');
  }, [release]);

  function stopSpeaking() {
    if (!playback.current) return;
    playback.current = null;
    synthesis.cancel();
    setSpeakingTurn(null);
  }

  function toggleRecording(language, onTranscript) {
    if (recording.current) {
      recording.current.stop();
      return;
    }
    if (!Recognition) return;

    stopSpeaking();
    let recognition;
    try {
      recognition = new Recognition();
    } catch {
      setNotice(microphoneStartError);
      return;
    }
    recognition.lang = language;
    recognition.interimResults = false;
    recognition.continuous = false;
    let heardSpeech = false;

    recognition.onresult = (event) => {
      if (recording.current !== recognition) return;
      const transcript = Array.from(event.results).slice(event.resultIndex)
        .filter((result) => result.isFinal)
        .map((result) => result[0]?.transcript?.trim())
        .filter(Boolean).join(' ');
      if (!transcript) return;
      heardSpeech = true;
      onTranscript(transcript, language);
      setNotice('Review your transcript, then choose Send.');
    };
    recognition.onerror = (event) => {
      if (recording.current !== recognition) return;
      recording.current = null;
      setListening(false);
      setNotice(recognitionErrors[event.error] ?? 'Voice input is unavailable. You can still type your message.');
    };
    recognition.onend = () => {
      if (recording.current !== recognition) return;
      recording.current = null;
      setListening(false);
      if (!heardSpeech) setNotice(recognitionErrors['no-speech']);
    };

    recording.current = recognition;
    setNotice(language === 'hi-IN' ? 'Listening in Hinglish…' : 'Listening in English (India)…');
    setListening(true);
    try {
      recognition.start();
    } catch {
      recording.current = null;
      setListening(false);
      setNotice(microphoneStartError);
    }
  }

  function toggleReply(turn) {
    if (!synthesis || !Utterance || recording.current || !turn.text) return;
    if (speakingTurn === turn.id) {
      stopSpeaking();
      return;
    }

    stopSpeaking();
    setNotice('');
    const utterance = new Utterance(turn.text);
    utterance.lang = turn.responseLanguage || (/\p{Script=Devanagari}/u.test(turn.text) ? 'hi-IN' : 'en-IN');
    const voice = matchingVoice(synthesis.getVoices(), utterance.lang);
    if (voice) utterance.voice = voice;
    utterance.onend = () => {
      if (playback.current !== utterance) return;
      playback.current = null;
      setSpeakingTurn(null);
    };
    utterance.onerror = () => {
      if (playback.current !== utterance) return;
      playback.current = null;
      setSpeakingTurn(null);
      setNotice(playbackError);
    };

    playback.current = utterance;
    setSpeakingTurn(turn.id);
    try {
      synthesis.speak(utterance);
    } catch {
      utterance.onerror();
    }
  }

  return {
    canDictate: Boolean(Recognition), canReadAloud: Boolean(synthesis && Utterance),
    listening, speakingTurn, notice, resetVoice, toggleRecording, toggleReply,
  };
}
