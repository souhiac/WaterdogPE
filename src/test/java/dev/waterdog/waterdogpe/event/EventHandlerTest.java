/*
 * Copyright 2026 WaterdogTEAM
 * Licensed under the GNU General Public License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.waterdog.waterdogpe.event;

import dev.waterdog.waterdogpe.ProxyServer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

class EventHandlerTest {
    private static class OrderedEvent extends Event {
        final List<String> calls = new ArrayList<>();
    }

    @CompletableEvent
    private static final class Completable extends OrderedEvent {}

    @AsyncEvent
    private static final class Async extends OrderedEvent {}

    @Test
    void keepsPriorityAndSubscriptionOrderAcrossDispatchModes() throws Exception {
        EventManager manager = new EventManager(mock(ProxyServer.class, RETURNS_DEEP_STUBS));
        try {
            EventHandler handler = new EventHandler(OrderedEvent.class, manager);
            handler.subscribe(event -> ((OrderedEvent) event).calls.add("last"), EventPriority.HIGHEST);
            handler.subscribe(event -> ((OrderedEvent) event).calls.add("one"), EventPriority.NORMAL);
            handler.subscribe(event -> ((OrderedEvent) event).calls.add("first"), EventPriority.LOWEST);
            handler.subscribe(event -> ((OrderedEvent) event).calls.add("two"), EventPriority.NORMAL);

            for (OrderedEvent event : List.of(new OrderedEvent(), new Completable(), new Async(), new OrderedEvent())) {
                var result = handler.handle(event);
                if (event.isCompletable()) {
                    assertSame(event, result.get(5, TimeUnit.SECONDS));
                } else {
                    assertNull(result);
                }
                assertEquals(List.of("first", "one", "two", "last"), event.calls);
            }
        } finally {
            manager.getThreadedExecutor().shutdownNow();
        }
    }
}
