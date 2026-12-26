package com.libdbm.ugf.parser;

/** An event delivered to a {@link ParseObserver}: one of the records in {@link ParseEvents}. */
public sealed interface ParseEvent
    permits ParseEvents.Start,
        ParseEvents.End,
        ParseEvents.Predict,
        ParseEvents.Scan,
        ParseEvents.Complete,
        ParseEvents.Unification,
        ParseEvents.ConstraintEval,
        ParseEvents.Position,
        ParseEvents.Unexpected {}
