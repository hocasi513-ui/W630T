package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.0.11 — 통역 화면 외국어 번역문 아래 "한글 발음 표기" 검증(기기 없이 순수 JUnit).
 *
 * <ul>
 *   <li>외국어 판별: 영어·일본어·중국어·스페인어·베트남어는 표기 대상, 한국어 문장·짧은 조각은 제외</li>
 *   <li>발음 줄 포맷: "발음: ..." — 답에 붙은 머리말·따옴표·여러 줄은 떼고 한 줄만</li>
 *   <li>캐시·중복 방지: 같은 문장은 한 번만 묻고 기억한 발음을 다시 쓴다</li>
 *   <li>상태 기계: 자막 조각마다 묻지 않고 문장이 끝났을 때만, 한국어로 바뀌면 숨김</li>
 * </ul>
 */
public class PronunciationHintTest {

    private static final String QUESTION = "Where is the restroom?";
    private static final String PRON = "웨어 이즈 더 레스트룸?";

    @Before
    public void setUp() {
        PronunciationHint.clearCacheForTest();
    }

    @After
    public void tearDown() {
        PronunciationHint.clearCacheForTest();
    }

    // ---- 1. 외국어 판별 ----

    @Test
    public void foreignSentencesNeedPronunciation() {
        assertTrue("영어", PronunciationHint.needsPronunciation("Where is the restroom?", false));
        assertTrue("일본어", PronunciationHint.needsPronunciation("すみません、駅はどこですか？", false));
        assertTrue("중국어", PronunciationHint.needsPronunciation("谢谢", false));
        assertTrue("스페인어", PronunciationHint.needsPronunciation("¿Dónde está el baño?", false));
        assertTrue("베트남어", PronunciationHint.needsPronunciation("Xin chào, bạn khỏe không?", false));
        assertTrue("러시아어", PronunciationHint.needsPronunciation("Спасибо", false));
        assertTrue("영어 한 단어 반복", PronunciationHint.needsPronunciation("Okay okay", false));
    }

    @Test
    public void koreanSentencesAreExcluded() {
        assertFalse("한국어", PronunciationHint.needsPronunciation("화장실이 어디예요?", false));
        assertFalse("한국어 문장에 짧은 영어 이름이 섞여도 한국어",
                PronunciationHint.needsPronunciation("제 이름은 Kim 이에요", false));
        assertFalse("번역 표시가 한국어면 외국어 같아도 제외",
                PronunciationHint.needsPronunciation("Where is the restroom?", true));
        assertFalse("null", PronunciationHint.needsPronunciation(null, false));
        assertFalse("빈 문자열", PronunciationHint.needsPronunciation("   ", false));
        assertFalse("기호만", PronunciationHint.needsPronunciation("?!...", false));
        assertFalse("글자 한 개(판단 이르다)", PronunciationHint.needsPronunciation("A", false));
    }

    @Test
    public void settledOnlyWhenSentenceEnds() {
        assertTrue(PronunciationHint.isSettled("Where is the restroom?"));
        assertTrue(PronunciationHint.isSettled("ありがとう。"));
        assertTrue(PronunciationHint.isSettled("Xin chào!"));
        assertFalse("아직 이어지는 조각", PronunciationHint.isSettled("Where is the"));
        assertFalse(PronunciationHint.isSettled(""));
        assertFalse(PronunciationHint.isSettled(null));
    }

    // ---- 2. 발음 줄 포맷 ----

    @Test
    public void formatLineAddsPrefixAndKeepsQuestionMark() {
        assertEquals("발음: 웨어 이즈 더 레스트룸?",
                PronunciationHint.formatLine("웨어 이즈 더 레스트룸?"));
        assertEquals("발음: 스미마셍", PronunciationHint.formatLine("스미마셍"));
    }

    @Test
    public void cleanAnswerStripsPrefixQuotesAndExtraLines() {
        assertEquals("웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("발음: 웨어 이즈 더 레스트룸?"));
        assertEquals("웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("[발음] 웨어 이즈 더 레스트룸?"));
        assertEquals("웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("\"웨어 이즈 더 레스트룸?\""));
        assertEquals("웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("발음 : 웨어 이즈 더 레스트룸?"));
        assertEquals("발음 머리말이 여러 겹이어도 한 번만",
                "웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("[발음] 발음: 웨어 이즈 더 레스트룸?"));
        assertEquals("여러 줄이면 첫 줄만",
                "웨어 이즈 더 레스트룸?", PronunciationHint.cleanAnswer("발음: 웨어 이즈 더 레스트룸?\n(뜻: 화장실이 어디예요?)"));
        assertEquals("영어 설명뿐이면 버린다", "", PronunciationHint.cleanAnswer("where is the restroom"));
        assertEquals("빈 답", "", PronunciationHint.cleanAnswer(""));
        assertEquals("null", "", PronunciationHint.cleanAnswer(null));
        assertEquals("빈 답이면 줄도 없다", "", PronunciationHint.formatLine("  "));
    }

    @Test
    public void promptAsksOnlyForPronunciationInHangul() {
        String prompt = PronunciationHint.promptFor(QUESTION);
        assertTrue(prompt.contains(QUESTION));
        assertTrue("번역하지 말고 발음만", prompt.contains("번역하거나 뜻을 설명하지 마라"));
        assertTrue("한글로만", prompt.contains("한글로만"));
        assertTrue("예시 포함", prompt.contains("웨어 이즈 더 레스트룸?"));
    }

    // ---- 3. 캐시·중복 방지 ----

    @Test
    public void cacheRemembersPronunciationPerSentence() {
        assertNull("처음엔 없다", PronunciationHint.cached(QUESTION));
        PronunciationHint.remember(QUESTION, "발음: 웨어 이즈 더 레스트룸?");
        assertEquals("기억해 둔 발음을 그대로 돌려준다", PRON, PronunciationHint.cached(QUESTION));
        assertEquals("앞뒤 공백·대소문자가 달라도 같은 문장", PRON,
                PronunciationHint.cached("  where is the   RESTROOM? "));
        assertNull("다른 문장은 없다", PronunciationHint.cached("How much is it?"));
        PronunciationHint.remember("빈 문장", "   ");
        assertNull("빈 발음은 기억하지 않는다", PronunciationHint.cached("빈 문장"));
    }

    // ---- 4. 상태 기계 ----

    private static final class FakeView implements PronunciationHints.View {
        final List<String> shown = new ArrayList<>();
        /** 지금 화면에 보이는 발음 줄(숨기면 null). */
        String visible;
        int hides;

        @Override
        public void showLine(String line) {
            shown.add(line);
            visible = line;
        }

        @Override
        public void hideLine() {
            hides++;
            visible = null;
        }

        String lastShown() {
            return visible;
        }
    }

    private static final class FakeTimer implements PronunciationHints.Timer {
        final List<Runnable> pending = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();

        @Override
        public void schedule(Runnable task, long delayMs) {
            pending.add(task);
            delays.add(delayMs);
        }

        @Override
        public void cancel(Runnable task) {
            pending.remove(task);
        }

        int pendingCount() {
            return pending.size();
        }

        void fireAll() {
            for (Runnable task : new ArrayList<>(pending)) {
                pending.remove(task);
                task.run();
            }
        }
    }

    private static final class FakeAsker implements PronunciationHints.Asker {
        final List<String> asked = new ArrayList<>();
        final List<Answer> answers = new ArrayList<>();

        @Override
        public void ask(String sentence, Answer answer) {
            asked.add(sentence);
            answers.add(answer);
        }

        void answer(int index, String sentence, String pronunciation) {
            answers.get(index).onPronunciation(sentence, pronunciation);
        }
    }

    private static final class Fixture {
        final FakeView view = new FakeView();
        final FakeTimer timer = new FakeTimer();
        final FakeAsker asker = new FakeAsker();
        final PronunciationHints hints = new PronunciationHints(view, asker, timer);
    }

    @Test
    public void foreignTranslationRequestsPronunciationAndShowsLine() {
        Fixture f = new Fixture();
        f.hints.onTranslated(QUESTION, false, true);

        assertEquals("한국어가 아니면 묻는다", 1, f.asker.asked.size());
        assertEquals(QUESTION, f.asker.asked.get(0));
        assertNull("답이 오기 전에는 발음 줄이 없다", f.view.lastShown());

        f.asker.answer(0, QUESTION, "웨어 이즈 더 레스트룸?");

        assertEquals("발음: ... 줄로 보여 준다", "발음: 웨어 이즈 더 레스트룸?", f.view.lastShown());
        assertEquals("같은 문장은 캐시에 남는다", PRON, PronunciationHint.cached(QUESTION));
    }

    @Test
    public void koreanTranslationNeverAsksAndHidesLine() {
        Fixture f = new Fixture();
        f.hints.onTranslated(QUESTION, false, true);
        f.asker.answer(0, QUESTION, "웨어 이즈 더 레스트룸?");
        assertEquals("발음: 웨어 이즈 더 레스트룸?", f.view.lastShown());

        f.hints.onTranslated("화장실이 어디예요?", true, true);

        assertEquals("한국어 문장은 묻지 않는다", 1, f.asker.asked.size());
        assertNull("한국어로 바뀌면 발음 줄을 숨긴다", f.view.lastShown());
        assertTrue("숨김 호출이 있었다", f.view.hides > 0);
    }

    @Test
    public void partialFragmentsAreNotAskedUntilSentenceSettles() {
        Fixture f = new Fixture();
        f.hints.onTranslated("Where", false, false);
        f.hints.onTranslated("Where is", false, false);
        f.hints.onTranslated("Where is the", false, false);
        assertEquals("이어지는 조각마다 묻지 않는다", 0, f.asker.asked.size());
        assertEquals(0, f.timer.pendingCount());

        // 문장 끝 부호가 붙으면 잠깐(중복 방지 Debounce) 뒤 묻는다.
        f.hints.onTranslated("Where is the restroom?", false, false);
        assertEquals("아직 묻지 않고 예약만 한다", 0, f.asker.asked.size());
        assertEquals(1, f.timer.pendingCount());
        assertEquals(Long.valueOf(PronunciationHints.DEBOUNCE_MS), f.timer.delays.get(0));

        f.timer.fireAll();
        assertEquals(1, f.asker.asked.size());
        assertEquals(QUESTION, f.asker.asked.get(0));
    }

    @Test
    public void sameSentenceIsAskedOnlyOnce() {
        Fixture f = new Fixture();
        f.hints.onTranslated(QUESTION, false, true);
        f.hints.onTranslated(QUESTION, false, true);
        f.hints.onTranslated(QUESTION + " ", false, true);
        assertEquals("같은 문장은 한 번만 묻는다", 1, f.asker.asked.size());

        f.asker.answer(0, QUESTION, "웨어 이즈 더 레스트룸?");
        // 답이 온 뒤 같은 문장이 다시 와도 캐시에서 바로 보여 주고 다시 묻지 않는다.
        f.view.visible = null;
        f.hints.onTranslated(QUESTION, false, true);
        assertEquals("다시 묻지 않는다", 1, f.asker.asked.size());
        assertEquals("기억한 발음을 곧바로 보여 준다", "발음: 웨어 이즈 더 레스트룸?", f.view.lastShown());
    }

    @Test
    public void lateAnswerForOldSentenceIsIgnored() {
        Fixture f = new Fixture();
        f.hints.onTranslated("Where is the restroom?", false, true);
        f.hints.onTranslated("How much is it?", false, true);
        assertEquals(2, f.asker.asked.size());

        f.view.visible = null;
        f.asker.answer(0, "Where is the restroom?", "웨어 이즈 더 레스트룸?");
        assertNull("그 사이 문장이 바뀌었으면 늦은 답은 버린다", f.view.lastShown());

        f.asker.answer(1, "How much is it?", "하우 머치 이즈 잇?");
        assertEquals("지금 문장의 발음만 보여 준다", "발음: 하우 머치 이즈 잇?", f.view.lastShown());
    }

    @Test
    public void failedLookupHidesLineAndCanRetrySameSentence() {
        Fixture f = new Fixture();
        f.hints.onTranslated(QUESTION, false, true);
        f.asker.answer(0, QUESTION, "");
        assertNull("발음을 못 구하면 줄을 숨긴다", f.view.lastShown());

        f.hints.onTranslated(QUESTION, false, true);
        assertEquals("같은 문장이 다시 오면 한 번 더 시도한다", 2, f.asker.asked.size());
    }

    @Test
    public void pendingAskIsCancelledWhenTranslationChanges() {
        Fixture f = new Fixture();
        f.hints.onTranslated("Where is the restroom?", false, false);
        assertEquals(1, f.timer.pendingCount());
        f.hints.clear();
        assertEquals("지우면 예약도 취소한다", 0, f.timer.pendingCount());
        assertFalse(f.hints.hasPendingAsk());
    }
}
