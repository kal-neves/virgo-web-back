package br.gov.agu.virgo_back.identidade.api;

import br.gov.agu.virgo_back.identidade.application.AutenticarService;
import br.gov.agu.virgo_back.identidade.application.CredenciaisPje;
import br.gov.agu.virgo_back.identidade.domain.IdConsultante;
import br.gov.agu.virgo_back.identidade.domain.Perfil;
import br.gov.agu.virgo_back.identidade.domain.SituacaoUsuario;
import br.gov.agu.virgo_back.identidade.persistence.UsuarioRepository;
import br.gov.agu.virgo_back.identidade.session.CredenciaisSessaoStore;
import br.gov.agu.virgo_back.identidade.session.SessaoVirgo;
import br.gov.agu.virgo_back.shared.security.SecurityConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@RestController
@RequestMapping("/api/sessao")
public class SessaoController {
    private final AutenticarService autenticacao;
    private final CredenciaisSessaoStore sessoes;
    private final UsuarioRepository usuarios;
    private final CookieCsrfTokenRepository csrfTokens;

    public SessaoController(AutenticarService autenticacao, CredenciaisSessaoStore sessoes,
                           UsuarioRepository usuarios, CookieCsrfTokenRepository csrfTokens) {
        this.autenticacao = autenticacao;
        this.sessoes = sessoes;
        this.usuarios = usuarios;
        this.csrfTokens = csrfTokens;
    }

    @GetMapping("/csrf")
    public CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getToken());
    }

    @PostMapping
    public SessaoResponse entrar(@RequestBody LoginRequest login,
                                @AuthenticationPrincipal @Nullable SessaoVirgo anterior,
                                HttpServletRequest request, HttpServletResponse response) {
        if (login.idConsultante() == null || login.senha() == null) {
            throw new IllegalArgumentException("Credenciais obrigatorias");
        }
        var credenciais = new CredenciaisPje(login.senha(), new IdConsultante(login.idConsultante()));
        var nova = autenticacao.iniciarSessao(credenciais);
        try {
            var resultado = resposta(nova);
            if (anterior != null) sessoes.encerrar(anterior.id());
            csrfTokens.saveToken(null, request, response);
            response.addHeader(HttpHeaders.SET_COOKIE, SecurityConfig.cookieSessao(nova.id()).toString());
            return resultado;
        } catch (RuntimeException | Error falha) {
            sessoes.encerrar(nova.id());
            throw falha;
        }
    }

    @GetMapping
    public SessaoResponse consultar(@AuthenticationPrincipal SessaoVirgo sessao) {
        return resposta(sessao);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sair(@AuthenticationPrincipal SessaoVirgo sessao,
                     HttpServletRequest request, HttpServletResponse response) {
        sessoes.encerrar(sessao.id());
        SecurityContextHolder.clearContext();
        csrfTokens.saveToken(null, request, response);
        response.addHeader(HttpHeaders.SET_COOKIE, SecurityConfig.removerCookieSessao().toString());
    }

    @PostMapping("/atividade")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void registrarAtividade(@AuthenticationPrincipal SessaoVirgo sessao) {
        if (!sessoes.registrarAtividade(sessao.id())) throw new SecurityException("Sessao expirada");
    }

    private SessaoResponse resposta(SessaoVirgo sessao) {
        var atual = sessoes.buscar(sessao.id()).orElseThrow(() -> new SecurityException("Sessao expirada"));
        var usuario = usuarios.buscarPorId(atual.usuario()).orElse(null);
        if (usuario == null || usuario.situacao() != SituacaoUsuario.ATIVO) {
            sessoes.encerrar(atual.id());
            throw new SecurityException("Sessao indisponivel");
        }
        return new SessaoResponse(usuario.id().valor(), usuario.perfil(), usuario.cadastroCompleto(),
                atual.ultimaAtividade(), atual.consultasAtivas());
    }

    public record LoginRequest(String idConsultante, String senha) {
        @Override
        public @NonNull String toString() { return "LoginRequest"; }
    }

    public record SessaoResponse(String idConsultante, Perfil perfil, boolean cadastroCompleto,
                                 Instant ultimaAtividade, int consultasAtivas) { }

    public record CsrfResponse(String headerName, String token) { }
}
