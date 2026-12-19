package com.kangseongsig.w630t;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 0.8.3 — 메인 화면 전체 스크롤(NestedScrollView)과 안경 사진 가져오기·비우기 2열 배치.
 *
 * <p>성식 님이 갤럭시 Z 폴드 펼친 화면에서 메인 화면이 스크롤되지 않아 아래쪽
 * [헤이 제니 호출 대기]·[실시간 대화]·[🛑 앱 완전 종료]가 잘려 보인다고 알려 주셔서
 * 화면 전체를 스크롤 가능하게 감쌌다. 작은 화면에서 실제로 아래 끝까지 내려가는지 확인한다.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class MainScrollTest {

    private Context app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Prefs.setSaveGallery(app, true);
        Prefs.setGlasses(app, "", "");
        Prefs.setApiKey(app, "test-key");
        Prefs.setWakeWord(app, false);
        Prefs.setPhoneCamera(app, false);
        AppState.setVisible(false);
        LiveSessionService.exitKillsProcess = false;
        AppExit.finishAll();
    }

    /** 화면(decor)을 지정한 크기(px)로 measure/layout 한다. Robolectric 기본 밀도는 1.0(1px=1dp). */
    private static void layout(View decor, int width, int height) {
        int w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
        decor.measure(w, h);
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
    }

    @Test
    public void mainScreenIsWrappedInFillViewportNestedScrollView() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View scroll = activity.findViewById(R.id.mainScroll);
        ViewGroup root = activity.findViewById(R.id.mainRoot);
        assertNotNull("바깥 메인 스크롤(mainScroll)", scroll);
        assertNotNull("메인 화면 내용(mainRoot)", root);
        assertTrue("mainScroll 은 NestedScrollView 여야 한다", scroll instanceof NestedScrollView);
        assertTrue("화면이 남아도 내용이 꽉 차도록 fillViewport", ((NestedScrollView) scroll).isFillViewport());
        assertSame("mainRoot 가 mainScroll 바로 아래에 있어야 한다", scroll, root.getParent());
        assertEquals("mainScroll 자식은 mainRoot 하나", 1, ((ViewGroup) scroll).getChildCount());
    }

    @Test
    public void smallScreenScrollsDownToExitButton() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View decor = activity.getWindow().getDecorView();
        layout(decor, 360, 640); // 작은 폰 화면(360×640dp)

        NestedScrollView scroll = activity.findViewById(R.id.mainScroll);
        ViewGroup root = activity.findViewById(R.id.mainRoot);
        Button exit = activity.findViewById(R.id.exitButton);

        assertNotNull(exit);
        assertEquals(View.VISIBLE, exit.getVisibility());
        assertTrue("작은 화면에서는 내용 높이가 화면보다 커야 한다 (내용 "
                        + root.getMeasuredHeight() + "px / 화면 " + scroll.getHeight() + "px)",
                root.getMeasuredHeight() > scroll.getHeight());
        assertTrue("작은 화면에서 아래로 스크롤할 수 있어야 한다", scroll.canScrollVertically(1));

        // 맨 아래로 내리면 [🛑 앱 완전 종료]가 화면 안에 들어온다.
        scroll.scrollTo(0, root.getMeasuredHeight());
        assertTrue("맨 아래에서는 위로 스크롤할 수 있어야 한다", scroll.canScrollVertically(-1));
        int viewportBottom = scroll.getScrollY() + scroll.getHeight();
        assertTrue("맨 아래에서 앱 완전 종료 버튼 아래쪽이 화면 안에 와야 한다 (버튼 끝 "
                        + exit.getBottom() + "px / 화면 끝 " + viewportBottom + "px)",
                exit.getBottom() <= viewportBottom);
        assertTrue("맨 아래에서 앱 완전 종료 버튼 위쪽도 화면 안에 와야 한다",
                exit.getTop() >= scroll.getScrollY());
    }

    @Test
    public void foldUnfoldedWideShortScreenAlsoScrolls() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View decor = activity.getWindow().getDecorView();
        layout(decor, 697, 700); // 갤럭시 Z 폴드 펼친 화면 정도(넓고 상대적으로 짧은 화면)

        NestedScrollView scroll = activity.findViewById(R.id.mainScroll);
        ViewGroup root = activity.findViewById(R.id.mainRoot);
        Button exit = activity.findViewById(R.id.exitButton);

        if (root.getMeasuredHeight() > scroll.getHeight()) {
            assertTrue("내용이 화면보다 길면 스크롤 가능", scroll.canScrollVertically(1));
            scroll.scrollTo(0, root.getMeasuredHeight());
            int viewportBottom = scroll.getScrollY() + scroll.getHeight();
            assertTrue("스크롤 후 앱 완전 종료 버튼이 화면 안에 들어와야 한다",
                    exit.getBottom() <= viewportBottom);
        } else {
            // 화면이 내용보다 길면 fillViewport 덕분에 스크롤 없이도 버튼이 보인다.
            assertTrue("스크롤 없이도 앱 완전 종료 버튼이 화면 안에 있어야 한다",
                    exit.getBottom() <= scroll.getHeight());
        }
    }

    @Test
    public void wifiImportAndClearButtonsAreSideBySideTwoColumns() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        layout(activity.getWindow().getDecorView(), 360, 640);

        Button importButton = activity.findViewById(R.id.wifiImportButton);
        Button clearButton = activity.findViewById(R.id.wifiClearButton);
        TextView status = activity.findViewById(R.id.wifiImportStatusText);
        View card = activity.findViewById(R.id.wifiImportCard);

        assertNotNull(importButton);
        assertNotNull(clearButton);
        assertNotNull(status);
        assertNotNull(card);
        assertEquals("📶 안경 사진 가져오기", importButton.getText().toString());
        assertEquals("🗑️ 안경 비우기", clearButton.getText().toString());
        assertEquals(View.VISIBLE, importButton.getVisibility());
        assertEquals(View.VISIBLE, clearButton.getVisibility());
        assertEquals(View.VISIBLE, status.getVisibility());

        assertSame("두 버튼은 같은 가로 줄(LinearLayout)에 있어야 한다",
                importButton.getParent(), clearButton.getParent());
        ViewGroup row = (ViewGroup) importButton.getParent();
        assertEquals("가로 배치여야 한다",
                android.widget.LinearLayout.HORIZONTAL, ((android.widget.LinearLayout) row).getOrientation());
        assertTrue("가져오기 버튼 너비가 있어야 한다", importButton.getWidth() > 0);
        assertTrue("비우기 버튼 너비가 있어야 한다", clearButton.getWidth() > 0);
        assertEquals("두 버튼은 같은 무게(weight=1)로 반씩 나눈다",
                importButton.getWidth(), clearButton.getWidth());
        assertTrue("비우기 버튼은 가져오기 버튼 오른쪽에 나란히 있어야 한다",
                clearButton.getLeft() >= importButton.getRight());
        assertSame("같은 높이로 나란히", importButton.getTop(), clearButton.getTop());
        assertEquals("같은 높이로 나란히", importButton.getHeight(), clearButton.getHeight());
        assertTrue("비우기 버튼이 카드 오른쪽 밖으로 나가면 안 된다",
                clearButton.getRight() <= row.getWidth());
    }

    @Test
    public void transcriptScrollHasMinHeightAndNestedScrolling() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        View decor = activity.getWindow().getDecorView();
        layout(decor, 360, 640);

        ScrollView transcript = activity.findViewById(R.id.transcriptScroll);
        TextView transcriptText = activity.findViewById(R.id.transcriptText);
        assertNotNull(transcript);
        assertNotNull(transcriptText);
        assertTrue("대화 로그가 0 높이로 찌그러지면 안 된다", transcript.getMeasuredHeight() >= 180);
        assertTrue("바깥 스크롤과 겹치지 않게 중첩 스크롤이 켜져 있어야 한다",
                transcript.isNestedScrollingEnabled());

        // 대화가 길어져도 대화 로그는 정해진 높이 안에서 따로 스크롤되고, 바깥 화면을 무한정 늘리지 않는다.
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            longText.append("나: 테스트 대화 줄 " ).append(i).append("\n");
        }
        transcriptText.setText(longText.toString());
        layout(decor, 360, 640);
        assertTrue("긴 대화에서 대화 로그 자체가 스크롤되어야 한다", transcript.canScrollVertically(1));
        assertTrue("대화 카드가 페이지를 지나치게 늘리면 안 된다 (대화 로그 높이 "
                        + transcript.getMeasuredHeight() + "px)",
                transcript.getMeasuredHeight() <= 240);
        assertTrue("대화 로그가 화면 안에 있어야 한다", transcript.getHeight() > 0);
    }
}
