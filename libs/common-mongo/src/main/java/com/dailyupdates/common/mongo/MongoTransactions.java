package com.dailyupdates.common.mongo;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import com.mongodb.MongoException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs work in a MongoDB transaction, retrying when two transactions touch the same document.
 * MongoDB reports that as a "transient" error and expects the caller to start again.
 */
public class MongoTransactions {

    private static final int MAX_ATTEMPTS = 6;

    private final TransactionTemplate template;

    public MongoTransactions(PlatformTransactionManager manager) {
        this.template = new TransactionTemplate(manager);
    }

    /** The work may run more than once, so it must not have effects outside MongoDB. */
    public <T> T run(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return work.get();
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return template.execute(status -> work.get());
            } catch (RuntimeException e) {
                if (attempt == MAX_ATTEMPTS || !isTransient(e)) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    public void run(Runnable work) {
        run(() -> {
            work.run();
            return null;
        });
    }

    private static boolean isTransient(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof MongoException mongo
                    && mongo.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) {
                return true;
            }
        }
        return false;
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5, 20L << attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying a transaction", e);
        }
    }
}
