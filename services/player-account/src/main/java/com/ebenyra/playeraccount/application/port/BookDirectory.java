package com.ebenyra.playeraccount.application.port;

import com.ebenyra.playeraccount.domain.Book;
import java.util.Optional;
import java.util.UUID;

/** What S01 says of a book. Asked outside any transaction. */
public interface BookDirectory {

    /** Empty when S01 does not know the book; throws when it does not answer. */
    Optional<Book> book(UUID bookId);
}
