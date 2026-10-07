package com.rowad.notifications;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** No transport bean means no claim and no false DELIVERED status. */
@Component
public class EventDispatchWorker {
    private final EventDispatcher dispatcher;
    private final ObjectProvider<EventDeliveryGateway> gateways;

    public EventDispatchWorker(EventDispatcher dispatcher,
            ObjectProvider<EventDeliveryGateway> gateways) {
        this.dispatcher = dispatcher;
        this.gateways = gateways;
    }

    @Scheduled(fixedDelayString = "${rowad.events.poll-ms:2000}", scheduler = "eventTaskScheduler")
    public void poll() {
        EventDeliveryGateway gateway = gateways.getIfAvailable();
        if (gateway != null) dispatcher.dispatchBatch(gateway);
    }
}
