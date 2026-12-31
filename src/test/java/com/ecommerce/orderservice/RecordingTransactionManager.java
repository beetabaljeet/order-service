package com.ecommerce.orderservice;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * A transaction manager without a database that writes down what Spring asked of it: each new transaction
 * ("begin read-only" or "begin read-write"), then "commit" or "rollback". It also knows when a transaction is already
 * running, so REQUIRED joins it and MANDATORY works, as with a real one. Lets tests check where the
 * {@code @Transactional} boundaries really are, through the Spring proxies, without Docker.
 */
public class RecordingTransactionManager extends AbstractPlatformTransactionManager {

    private final ThreadLocal<Boolean> active = ThreadLocal.withInitial(() -> false);
    private final List<String> events = new ArrayList<>();

    public List<String> events() {
        return events;
    }

    public void clear() {
        events.clear();
    }

    @Override
    protected Object doGetTransaction() {
        return new Tx(active.get());
    }

    @Override
    protected boolean isExistingTransaction(Object transaction) {
        return ((Tx) transaction).existing;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        active.set(true);
        events.add(definition.isReadOnly() ? "begin read-only" : "begin read-write");
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        events.add("commit");
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        events.add("rollback");
    }

    @Override
    protected void doSetRollbackOnly(DefaultTransactionStatus status) {
        events.add("set rollback-only");
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
        active.set(false);
    }

    private record Tx(boolean existing) {
    }
}
