package com.eventledger.account.service;

import com.eventledger.account.dto.AccountResponse;
import com.eventledger.account.dto.BalanceResponse;
import com.eventledger.account.dto.TransactionRequest;
import com.eventledger.account.exception.DuplicateTransactionException;
import com.eventledger.account.model.Transaction;
import com.eventledger.account.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AccountService {
    
    private final TransactionRepository transactionRepository;
    
    @Transactional
    public void applyTransaction(String accountId, TransactionRequest request) {
        String traceId = MDC.get("traceId");
        
        log.info("Applying transaction - accountId: {}, eventId: {}, type: {}, amount: {}, traceId: {}", 
                accountId, request.getEventId(), request.getType(), request.getAmount(), traceId);
        
        // Check for duplicate transaction
        if (transactionRepository.findByEventId(request.getEventId()).isPresent()) {
            log.warn("Duplicate transaction detected - eventId: {}, traceId: {}", request.getEventId(), traceId);
            throw new DuplicateTransactionException("Transaction with eventId " + request.getEventId() + " already exists");
        }
        
        // Create and save transaction
        Transaction transaction = Transaction.builder()
                .eventId(request.getEventId())
                .accountId(accountId)
                .type(request.getType())
                .amount(request.getAmount())
                .currency(request.getCurrency())
                .eventTimestamp(Instant.parse(request.getEventTimestamp()))
                .processedAt(Instant.now())
                .metadata(request.getMetadata())
                .build();
        
        transactionRepository.save(transaction);
        
        log.info("Transaction applied successfully - eventId: {}, accountId: {}, traceId: {}", 
                request.getEventId(), accountId, traceId);
    }
    
    @Transactional(readOnly = true)
    public BalanceResponse getBalance(String accountId) {
        String traceId = MDC.get("traceId");
        
        BigDecimal balance = transactionRepository.calculateBalance(accountId);
        
        log.info("Retrieved balance - accountId: {}, balance: {}, traceId: {}", accountId, balance, traceId);
        
        return BalanceResponse.builder()
                .accountId(accountId)
                .balance(balance)
                .currency("USD")
                .build();
    }
    
    @Transactional(readOnly = true)
    public AccountResponse getAccount(String accountId) {
        String traceId = MDC.get("traceId");
        
        BigDecimal balance = transactionRepository.calculateBalance(accountId);
        List<Transaction> recentTransactions = transactionRepository
                .findByAccountIdOrderByEventTimestampDesc(accountId)
                .stream()
                .limit(10)
                .collect(Collectors.toList());
        
        long transactionCount = transactionRepository.countByAccountId(accountId);
        
        List<AccountResponse.TransactionSummary> summaries = recentTransactions.stream()
                .map(t -> AccountResponse.TransactionSummary.builder()
                        .eventId(t.getEventId())
                        .type(t.getType().name())
                        .amount(t.getAmount())
                        .eventTimestamp(t.getEventTimestamp().toString())
                        .build())
                .collect(Collectors.toList());
        
        log.info("Retrieved account details - accountId: {}, balance: {}, txCount: {}, traceId: {}", 
                accountId, balance, transactionCount, traceId);
        
        return AccountResponse.builder()
                .accountId(accountId)
                .balance(balance)
                .currency("USD")
                .transactionCount((int) transactionCount)
                .recentTransactions(summaries)
                .build();
    }
}
