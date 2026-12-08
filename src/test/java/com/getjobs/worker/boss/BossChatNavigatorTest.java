package com.getjobs.worker.boss;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BossChatNavigatorTest {

    @Test
    void confirmationClickGetsFullTimeoutEvenNearDetectionWindowEnd() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/1.html");
        AtomicBoolean dialogVisible = new AtomicBoolean(false);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        // Simulate dialog appearing after 80ms inside a 100ms detection window (only ~20ms left in detect window)
        long startNano = System.nanoTime();
        when(greetConfirm.count()).thenAnswer(inv -> {
            if (!dialogVisible.get() && (System.nanoTime() - startNano) >= 80_000_000L) {
                dialogVisible.set(true);
            }
            return dialogVisible.get() ? 1 : 0;
        });
        when(greetConfirm.isVisible()).thenAnswer(inv -> dialogVisible.get());
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            dialogVisible.set(false);
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=1");
            return null;
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        doAnswer(inv -> {
            Thread.sleep(25);
            return null;
        }).when(origin).waitForTimeout(100);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 120L)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 5_000L);
            assertNotNull(chat);
            assertSame(origin, chat.page());
            assertFalse(chat.repeat());
        }

        ArgumentCaptor<Locator.ClickOptions> clickOptions = ArgumentCaptor.forClass(Locator.ClickOptions.class);
        verify(greetConfirm).click(clickOptions.capture());
        assertNotNull(clickOptions.getValue().timeout);
        assertTrue(clickOptions.getValue().timeout >= 1_000.0,
                "Click timeout should not be starved by detection window remainder, got: " + clickOptions.getValue().timeout);
    }

    @Test
    void continuesWaitingWhenClickThrowsAfterNavigationAlreadyStarted() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);
        Locator input = mock(Locator.class);

        AtomicReference<String> currentUrl = new AtomicReference<>("https://www.zhipin.com/job_detail/2.html");

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenAnswer(inv -> currentUrl.get());
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);
        when(origin.locator(BossChatNavigator.INPUT)).thenReturn(input);
        when(input.first()).thenReturn(input);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doAnswer(inv -> {
            currentUrl.set("https://www.zhipin.com/web/geek/chat?id=2");
            throw new PlaywrightException("Execution context was destroyed, most likely because of a navigation");
        }).when(greetConfirm).click(any(Locator.ClickOptions.class));

        when(input.isVisible()).thenAnswer(inv -> currentUrl.get().contains("/web/geek/chat"));
        when(input.isEditable(any(Locator.IsEditableOptions.class))).thenReturn(true);

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L)) {
            BossChatNavigator.Chat chat = navigator.open(jobBtn, false, true, null, 3_000L);
            assertNotNull(chat);
            assertSame(origin, chat.page());
        }
    }

    @Test
    void returnsNullWhenConfirmationClickFailsWithoutNavigation() {
        Page origin = mock(Page.class);
        Locator jobBtn = mock(Locator.class);
        Locator greetConfirm = mock(Locator.class);
        Locator stays = mock(Locator.class);

        when(origin.isClosed()).thenReturn(false);
        when(origin.url()).thenReturn("https://www.zhipin.com/job_detail/3.html");
        when(origin.locator(BossChatNavigator.GREET_CONFIRM)).thenReturn(greetConfirm);
        when(origin.locator(BossChatNavigator.STAY)).thenReturn(stays);
        when(stays.count()).thenReturn(0);

        when(greetConfirm.count()).thenReturn(1);
        when(greetConfirm.isVisible()).thenReturn(true);
        when(greetConfirm.textContent()).thenReturn("继续沟通");
        doThrow(new PlaywrightException("Timeout exceeded"))
                .when(greetConfirm).click(any(Locator.ClickOptions.class));

        try (BossChatNavigator navigator = new BossChatNavigator(origin, 1_000L)) {
            assertNull(navigator.open(jobBtn, false, true, null, 3_000L));
        }
    }

    @Test
    void closeUsesRunBeforeUnloadFalseAndContinuesAfterErrors() {
        Page origin = mock(Page.class);
        Page popup1 = mock(Page.class);
        Page popup2 = mock(Page.class);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Consumer<Page>> listenerCaptor = ArgumentCaptor.forClass(Consumer.class);
        doNothing().when(origin).onPopup(listenerCaptor.capture());
        doThrow(new PlaywrightException("Target closed")).when(origin).offPopup(any());

        when(popup1.isClosed()).thenReturn(false);
        doThrow(new PlaywrightException("Close failed")).when(popup1).close(any(Page.CloseOptions.class));
        when(popup2.isClosed()).thenReturn(false);
        when(origin.isClosed()).thenReturn(false);

        BossChatNavigator navigator = new BossChatNavigator(origin);
        listenerCaptor.getValue().accept(popup1);
        listenerCaptor.getValue().accept(popup2);

        assertDoesNotThrow(navigator::close);

        ArgumentCaptor<Page.CloseOptions> closeOpts = ArgumentCaptor.forClass(Page.CloseOptions.class);
        verify(popup1).close(any(Page.CloseOptions.class));
        verify(popup2).close(closeOpts.capture());
        verify(origin).close(any(Page.CloseOptions.class));
        assertEquals(Boolean.FALSE, closeOpts.getValue().runBeforeUnload);
    }
}
