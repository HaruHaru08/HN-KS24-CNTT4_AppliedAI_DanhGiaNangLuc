package vn.rikkei.libra;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.loan.Loan;
import vn.rikkei.libra.loan.LoanRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class FresherFeatureTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private LoanRepository loanRepository;

    @Autowired
    private BookRepository bookRepository;

    @Test
    void renew_succeedsTwiceAndBlocksThirdTime() throws Exception {
        LocalDate initialDueDate = LocalDate.now().plusDays(9); // loan id=1 in data.sql

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.dueDate").value(initialDueDate.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(initialDueDate.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void renew_allowsLoanDueToday() throws Exception {
        LocalDate today = LocalDate.now();
        Loan dueToday = createLoan(1L, "due.today@example.com", today.minusDays(14), today, null, 0);

        mvc.perform(post("/api/loans/{id}/renew", dueToday.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));
    }

    @Test
    void renew_returnsExpectedErrorsInPriorityOrder() throws Exception {
        // 404 NOT_FOUND
        mvc.perform(post("/api/loans/9999/renew"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Loan id=3 in data.sql is both returned and past due -> must return ALREADY_RETURNED first
        mvc.perform(post("/api/loans/3/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));

        // Loan id=2 in data.sql is overdue -> OVERDUE
        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));

        // Overdue loan that already has renewCount=2 -> must return OVERDUE before RENEW_LIMIT
        LocalDate today = LocalDate.now();
        Loan overdueAndMaxed = createLoan(1L, "both@example.com", today.minusDays(20), today.minusDays(1), null, 2);
        mvc.perform(post("/api/loans/{id}/renew", overdueAndMaxed.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));
    }

    @Test
    void getReaderLoans_sortsByDueDateThenIdAndReturnsEmptyForUnknownReader() throws Exception {
        // an.nguyen@example.com has loan 2 (dueDate today-6) and loan 1 (dueDate today+9)
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[1].id").value(1));

        // Equal dueDates must be ordered by id ascending
        LocalDate sameDue = LocalDate.now().plusDays(5);
        Loan first = createLoan(1L, "tie@example.com", LocalDate.now().minusDays(9), sameDue, null, 0);
        Loan second = createLoan(2L, "tie@example.com", LocalDate.now().minusDays(9), sameDue, null, 0);

        mvc.perform(get("/api/readers/tie@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(first.getId()))
                .andExpect(jsonPath("$[1].id").value(second.getId()));

        // Unknown reader returns 200 with empty array
        mvc.perform(get("/api/readers/nobody@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void getReaderLoans_filtersByStatusAndRejectsInvalidStatus() throws Exception {
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].bookId").value(2))
                .andExpect(jsonPath("$[0].bookTitle").value("Sherlock Holmes Toàn Tập"))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000));

        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$[0].overdueDays").value(0))
                .andExpect(jsonPath("$[0].lateFee").value(0));

        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].status").value("RETURNED"))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));

        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void getReaderLoans_calculatesOverdueDaysAndLateFeeForAllEdgeCases() throws Exception {
        LocalDate today = LocalDate.now();
        String email = "edge.cases@example.com";

        // 1. Overdue: due 5 days ago, not returned
        Loan overdue = createLoan(1L, email, today.minusDays(19), today.minusDays(5), null, 0);
        // 2. Returned late: due 4 days ago, returned yesterday (3 days late)
        Loan returnedLate = createLoan(2L, email, today.minusDays(18), today.minusDays(4), today.minusDays(1), 0);
        // 3. Returned on due date: due 2 days ago, returned 2 days ago (0 days late)
        Loan returnedOnTime = createLoan(3L, email, today.minusDays(16), today.minusDays(2), today.minusDays(2), 0);
        // 4. Returned early: due yesterday, returned 3 days ago (0 days late)
        Loan returnedEarly = createLoan(4L, email, today.minusDays(15), today.minusDays(1), today.minusDays(3), 0);
        // 5. Active due today: due today, not returned (0 days overdue)
        Loan activeDueToday = createLoan(5L, email, today.minusDays(14), today, null, 0);

        mvc.perform(get("/api/readers/{email}/loans", email))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[0].id").value(overdue.getId()))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(5))
                .andExpect(jsonPath("$[0].lateFee").value(25000))
                .andExpect(jsonPath("$[1].id").value(returnedLate.getId()))
                .andExpect(jsonPath("$[1].status").value("RETURNED"))
                .andExpect(jsonPath("$[1].overdueDays").value(3))
                .andExpect(jsonPath("$[1].lateFee").value(15000))
                .andExpect(jsonPath("$[2].id").value(returnedOnTime.getId()))
                .andExpect(jsonPath("$[2].status").value("RETURNED"))
                .andExpect(jsonPath("$[2].overdueDays").value(0))
                .andExpect(jsonPath("$[2].lateFee").value(0))
                .andExpect(jsonPath("$[3].id").value(returnedEarly.getId()))
                .andExpect(jsonPath("$[3].status").value("RETURNED"))
                .andExpect(jsonPath("$[3].overdueDays").value(0))
                .andExpect(jsonPath("$[3].lateFee").value(0))
                .andExpect(jsonPath("$[4].id").value(activeDueToday.getId()))
                .andExpect(jsonPath("$[4].status").value("ACTIVE"))
                .andExpect(jsonPath("$[4].overdueDays").value(0))
                .andExpect(jsonPath("$[4].lateFee").value(0));
    }

    private Loan createLoan(Long bookId, String email, LocalDate borrowedAt,
                            LocalDate dueDate, LocalDate returnedAt, int renewCount) {
        Book book = bookRepository.findById(bookId).orElseThrow();
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(email);
        loan.setBorrowedAt(borrowedAt);
        loan.setDueDate(dueDate);
        loan.setReturnedAt(returnedAt);
        loan.setRenewCount(renewCount);
        return loanRepository.save(loan);
    }
}
