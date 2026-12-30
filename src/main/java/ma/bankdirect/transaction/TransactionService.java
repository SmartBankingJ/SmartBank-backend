package ma.bankdirect.transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import ma.bankdirect.dao.TransactionRepository;
import ma.bankdirect.dao.TransactionRepository.AccountRow;
import ma.bankdirect.exception.BusinessException;
import ma.bankdirect.exception.DataAccessException;
import ma.bankdirect.exception.InsufficientFundsException;
import ma.bankdirect.model.Transaction;
import ma.bankdirect.model.TransferReceipt;
import ma.bankdirect.model.TransferRequest;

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

    public TransactionService(Connections connections) {
        this(connections, Clock.systemUTC());
    }

    public TransactionService(Connections connections, Clock clock) {
        this.connections = connections;
        this.clock = clock;
        this.repository = new TransactionRepository();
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

        return inTransaction(c -> {
            List<AccountRow> locked = repository.lockAccounts(c, fromAccountId, toAccountId);
            if (locked.size() != 2) {
                throw inaccessibleAccount();
            }
            AccountRow first = locked.get(0);
            AccountRow second = locked.get(1);
            AccountRow source = first.id() == fromAccountId ? first : second;
            AccountRow destination = first.id() == toAccountId ? first : second;
            if (source.customerId() != customerId || destination.customerId() != customerId
                    || !"ACTIVE".equals(source.status()) || !"ACTIVE".equals(destination.status())) {
                throw inaccessibleAccount();
            }
            if (!source.currency().equals(destination.currency())) {
                throw new BusinessException("Les devises des comptes doivent être identiques.");
            }
            if (source.balance().compareTo(amount) < 0) {
                throw new InsufficientFundsException();
            }

            BigDecimal sourceBalance = source.balance().subtract(amount);
            BigDecimal destinationBalance = destination.balance().add(amount);
            repository.updateBalance(c, source.id(), sourceBalance);
            repository.updateBalance(c, destination.id(), destinationBalance);

            LocalDateTime executedAt = LocalDateTime.now(clock);
            String reference = "TRF-" + UUID.randomUUID().toString().replace("-", "");
            Transaction debit = Transaction.debit(source.id(), request, reference, sourceBalance, executedAt);
            debit.setCounterpartRib(destination.rib());
            Transaction credit = Transaction.credit(destination.id(), request, reference, destinationBalance, executedAt);
            credit.setCounterpartRib(source.rib());
            repository.insert(c, debit);
            repository.insert(c, credit);

            return new TransferReceipt(reference, amount, sourceBalance, executedAt);
        });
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
