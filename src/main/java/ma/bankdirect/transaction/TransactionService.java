package ma.bankdirect.transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import ma.bankdirect.dao.TransactionRepository;
import ma.bankdirect.dao.TransactionRepository.AccountRow;
import ma.bankdirect.exception.BusinessException;
import ma.bankdirect.exception.DataAccessException;
import ma.bankdirect.exception.InsufficientFundsException;
import ma.bankdirect.fraud.FraudCheck;
import ma.bankdirect.fraud.FraudDetectedException;
import ma.bankdirect.fraud.FraudResult;
import ma.bankdirect.model.Transaction;
import ma.bankdirect.model.TransferReceipt;
import ma.bankdirect.model.TransferRequest;
import ma.bankdirect.model.enums.TransactionType;

/** Customer-scoped transaction operations. The customer id must come from a trusted caller. */
public final class TransactionService {
    @FunctionalInterface
    public interface Connections {
        Connection open() throws SQLException;
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private final Connections connections;
    private final Clock clock;
    private final TransactionRepository repository;
    private final FraudCheck fraudCheck;

    public TransactionService(Connections connections) {
        this(connections, Clock.systemUTC(), FraudCheck.none());
    }

    public TransactionService(Connections connections, Clock clock) {
        this(connections, clock, FraudCheck.none());
    }

    public TransactionService(Connections connections, Clock clock, FraudCheck fraudCheck) {
        this.connections = Objects.requireNonNull(connections, "connections");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.fraudCheck = Objects.requireNonNull(fraudCheck, "fraudCheck");
        this.repository = new TransactionRepository();
    }

    public Optional<Long> accountIdByRib(String rib) {
        if (rib == null || rib.isBlank()) {
            throw new BusinessException("RIB invalide.");
        }
        return inTransaction(c -> repository.findAccountIdByRib(c, rib.trim()));
    }

    public TransferReceipt transfer(long customerId, TransferRequest request) {
        if (customerId <= 0) {
            throw new BusinessException("Client invalide.");
        }
        if (request == null || request.toAccountId() == null || request.beneficiaryId() != null) {
            throw new BusinessException("Seuls les virements internes sont pris en charge.");
        }
        long fromAccountId = request.fromAccountId();
        long toAccountId = request.toAccountId();
        if (fromAccountId <= 0 || toAccountId <= 0) {
            throw new BusinessException("Compte invalide.");
        }
        if (fromAccountId == toAccountId) {
            throw new BusinessException("Les comptes source et destinataire doivent être différents.");
        }
        BigDecimal amount = request.amount();
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2) {
            throw new BusinessException("Le montant doit être positif et comporter au plus deux décimales.");
        }

        try {
            return inTransaction(c -> {
                List<AccountRow> locked = repository.lockAccounts(c, fromAccountId, toAccountId);
                if (locked.size() != 2) {
                    throw inaccessibleAccount();
                }
                AccountRow first = locked.get(0);
                AccountRow second = locked.get(1);
                AccountRow source = first.id() == fromAccountId ? first : second;
                AccountRow destination = first.id() == toAccountId ? first : second;
                if (source.customerId() != customerId
                        || !"ACTIVE".equals(source.status()) || !"ACTIVE".equals(destination.status())) {
                    throw inaccessibleAccount();
                }
                if (!source.currency().equals(destination.currency())) {
                    throw new BusinessException("Les devises des comptes doivent être identiques.");
                }
                if (source.balance().compareTo(amount) < 0) {
                    throw new InsufficientFundsException();
                }

                LocalDateTime executedAt = LocalDateTime.now(clock);
                boolean externalTransfer = destination.customerId() != customerId;
                if (externalTransfer) {
                    FraudCheck.Verdict verdict = fraudCheck.check(
                            c, customerId, source.id(), destination.id(), amount, executedAt);
                    if (verdict.fraud()) {
                        throw new FraudDetectedException(new FraudResult(true, verdict.probability()));
                    }
                }

                BigDecimal sourceBalance = source.balance().subtract(amount);
                BigDecimal destinationBalance = destination.balance().add(amount);
                repository.updateBalance(c, source.id(), sourceBalance);
                repository.updateBalance(c, destination.id(), destinationBalance);

                String reference = "TRF-" + UUID.randomUUID().toString().replace("-", "");
                TransactionType type = externalTransfer
                        ? TransactionType.BENEFICIARY_TRANSFER
                        : TransactionType.INTERNAL_TRANSFER;
                Transaction debit = Transaction.debit(source.id(), request, reference, sourceBalance, executedAt);
                debit.setType(type);
                debit.setCounterpartRib(destination.rib());
                Transaction credit = Transaction.credit(destination.id(), request, reference, destinationBalance, executedAt);
                credit.setType(type);
                credit.setCounterpartRib(source.rib());
                repository.insert(c, debit);
                repository.insert(c, credit);

                return new TransferReceipt(reference, amount, sourceBalance, executedAt);
            });
        } catch (FraudDetectedException blocked) {
            recordFraudAlert(customerId, fromAccountId, toAccountId, amount,
                    blocked.getResult().getScore(), blocked.getMessage(), LocalDateTime.now(clock));
            throw blocked;
        }
    }

    public List<Transaction> listTransactions(long customerId) {
        if (customerId <= 0) {
            throw new BusinessException("Client invalide.");
        }
        return inTransaction(c -> repository.listForCustomer(c, customerId));
    }

    public TransactionPage listTransactions(long customerId, long page, int pageSize) {
        if (customerId <= 0) {
            throw new BusinessException("Client invalide.");
        }
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException("Les paramètres de pagination sont invalides.");
        }
        final long offset;
        try {
            offset = Math.multiplyExact(page - 1, (long) pageSize);
        } catch (ArithmeticException e) {
            throw new BusinessException("Les paramètres de pagination sont invalides.");
        }
        return inTransaction(c -> new TransactionPage(
                repository.listForCustomer(c, customerId, pageSize, offset),
                page, pageSize, repository.countForCustomer(c, customerId)));
    }

    private void recordFraudAlert(long customerId, long fromAccountId, long toAccountId,
                                  BigDecimal amount, double probability, String reason,
                                  LocalDateTime createdAt) {
        inTransaction(c -> {
            repository.insertFraudAlert(c, customerId, fromAccountId, toAccountId,
                    amount, probability, reason, createdAt);
            return null;
        });
    }

    private <T> T inTransaction(Work<T> work) {
        try (Connection c = connections.open()) {
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                try {
                    c.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (SQLException e) {
            throw new DataAccessException("Transaction database operation failed.", e);
        }
    }

    private static BusinessException inaccessibleAccount() {
        return new BusinessException("Compte introuvable ou inaccessible.");
    }
}
