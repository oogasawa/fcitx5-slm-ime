package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** A number of chunks: recorded in the plan, or not known until the step is run. */
public sealed interface Count permits Count.Known, Count.Unknown {

    record Known(long n) implements Count {
        @Override
        public String toString() {
            return String.format("%,d", n);
        }
    }

    record Unknown(String why) implements Count {
        @Override
        public String toString() {
            return "unknown (" + why + ")";
        }
    }

    static Count known(long n) {
        return new Known(n);
    }

    static Count unknown(String why) {
        return new Unknown(why);
    }
}
