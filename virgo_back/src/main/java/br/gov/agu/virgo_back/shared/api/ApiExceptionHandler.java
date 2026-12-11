package br.gov.agu.virgo_back.shared.api;

import br.gov.agu.virgo_back.identidade.api.SessaoController;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = SessaoController.class)
public class ApiExceptionHandler {
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Void> formatoInvalido() {
        return ResponseEntity.status(415).build();
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Void> entradaInvalida() {
        return ResponseEntity.badRequest().build();
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Void> acessoNegado() {
        return ResponseEntity.status(401).build();
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Void> autenticacaoIndisponivel() {
        return ResponseEntity.status(503).build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Void> falhaInesperada() {
        return ResponseEntity.internalServerError().build();
    }
}
