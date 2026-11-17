package com.roamly.identity.event;

/** Records committed consumer registration facts without sending messages inside the business transaction. */
public interface ConsumerRegistrationEvents {
    /** Joins the identity account/profile transaction; no password, phone or token enters the event. */
    void registered(Long userId);
}
