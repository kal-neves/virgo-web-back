package br.gov.agu.virgo_back.shared.security;

import br.gov.agu.virgo_back.identidade.application.CredenciaisPje;
import br.gov.agu.virgo_back.identidade.domain.*;
import br.gov.agu.virgo_back.identidade.persistence.UsuarioRepository;
import br.gov.agu.virgo_back.identidade.session.CredenciaisJobStore;
import br.gov.agu.virgo_back.identidade.session.CredenciaisSessaoStore;
import br.gov.agu.virgo_back.identidade.session.SessaoVirgo;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitConfig(SecurityConfigTest.Config.class)
@WebAppConfiguration
class SecurityConfigTest {
    private static final Instant INICIO = Instant.parse("2026-11-17T12:00:00Z");
    @Autowired WebApplicationContext contexto;
    @Autowired FilterChainProxy filtros;
    @Autowired CredenciaisSessaoStore sessoes;
    @Autowired UsuarioRepository usuarios;
    @Autowired Clock clock;
    private final AtomicReference<Instant> agora = new AtomicReference<>(INICIO);
    private final Usuario usuario = new Usuario(new IdConsultante("01234567890"), "Maria", "maria@example.test",
            "123", Perfil.COMUM, SituacaoUsuario.ATIVO, true, INICIO);
    private SessaoVirgo sessao;
    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        reset(usuarios, clock);
        when(clock.instant()).thenAnswer(_ -> agora.get());
        when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.of(usuario));
        sessao = sessoes.criar(usuario, new CredenciaisPje("senha-ficticia", usuario.id()));
        mvc = MockMvcBuilders.webAppContextSetup(contexto).addFilters(filtros).build();
    }

    @AfterEach
    void limpar() {
        sessoes.encerrar(sessao.id());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        SecurityContextHolder.clearContext();
    }

    @Test
    void exigeCookieValidoSemAceitarIdentidadeEnviadaPeloCliente() throws Exception {
        mvc.perform(get("/api/perfil").param("usuario", usuario.id().valor()))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
        mvc.perform(get("/api/perfil").header("Authorization", "Basic dXNlcjpwYXNz"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/perfil").cookie(cookieSessao()))
                .andExpect(status().isOk()).andExpect(content().string("ROLE_COMUM,CADASTRO_COMPLETO"));
        verify(usuarios, times(1)).buscarPorId(usuario.id());
    }

    @Test
    void rejeitaCookiesMalformadosDesconhecidosOuDuplicados() throws Exception {
        for (String valor : new String[]{"invalido", "1-1-1-1-1", UUID.randomUUID().toString()}) {
            mvc.perform(get("/api/perfil").cookie(new Cookie(SecurityConfig.COOKIE_SESSAO, valor)))
                    .andExpect(status().isUnauthorized())
                    .andExpect(cookie().maxAge(SecurityConfig.COOKIE_SESSAO, 0));
        }
        mvc.perform(get("/api/perfil").cookie(cookieSessao(), cookieSessao())).andExpect(status().isUnauthorized());
        verifyNoInteractions(usuarios);
    }

    @Test
    void leituraNaoRenovaSessaoNemCriaHttpSession() throws Exception {
        agora.set(INICIO.plus(Duration.ofMinutes(59)));
        var resposta = mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isOk()).andReturn();
        assertNull(resposta.getRequest().getSession(false));
        assertEquals(INICIO, sessoes.buscar(sessao.id()).orElseThrow().ultimaAtividade());
        agora.set(INICIO.plus(Duration.ofMinutes(60)));
        mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isUnauthorized());
        assertTrue(sessoes.buscar(sessao.id()).isEmpty());
    }

    @Test
    void inativacaoBloqueiaNovoAcessoSemEncerrarLeaseDoJob() throws Exception {
        try (var reserva = sessoes.reservarJob(sessao.id(), UUID.randomUUID(), new CredenciaisJobStore())) {
            when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.of(new Usuario(usuario.id(), "Maria",
                    "maria@example.test", "123", Perfil.COMUM, SituacaoUsuario.INATIVO, true, INICIO)));
            mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isUnauthorized());
            assertTrue(sessoes.buscar(sessao.id()).isEmpty());
            assertEquals(usuario.id(), reserva.credenciais().login());
        }
    }

    @Test
    void consultaPerfilAtualSemGuardarPermissoesAntigas() throws Exception {
        when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.of(new Usuario(usuario.id(), null,
                null, null, Perfil.ADMIN, SituacaoUsuario.ATIVO, false, INICIO)));
        mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isOk())
                .andExpect(content().string("ROLE_ADMIN"));
        when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.of(usuario));
        mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isOk())
                .andExpect(content().string("ROLE_COMUM,CADASTRO_COMPLETO"));
        when(usuarios.buscarPorId(usuario.id())).thenReturn(Optional.empty());
        mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isUnauthorized());
        assertTrue(sessoes.buscar(sessao.id()).isEmpty());
    }

    @Test
    void jobAtivoImpedeExpiracaoDuranteRequisicoes() throws Exception {
        try (var reserva = sessoes.reservarJob(sessao.id(), UUID.randomUUID(), new CredenciaisJobStore())) {
            agora.set(INICIO.plus(Duration.ofHours(2)));
            mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isOk());
            assertEquals(usuario.id(), reserva.credenciais().login());
        }
        agora.set(agora.get().plus(Duration.ofMinutes(60)));
        mvc.perform(get("/api/perfil").cookie(cookieSessao())).andExpect(status().isUnauthorized());
    }

    @Test
    void csrfProtegeLoginLogoutPerfilEAtividade() throws Exception {
        mvc.perform(post("/api/sessao")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/sessao").cookie(cookieSessao())).andExpect(status().isForbidden());
        mvc.perform(put("/api/perfil").cookie(cookieSessao())).andExpect(status().isForbidden());
        mvc.perform(post("/api/sessao/atividade").cookie(cookieSessao())).andExpect(status().isForbidden());
        var bootstrap = mvc.perform(get("/api/sessao/csrf").secure(true)).andExpect(status().isOk())
                .andExpect(cookie().secure("__Host-VIRGO_CSRF", true))
                .andExpect(cookie().httpOnly("__Host-VIRGO_CSRF", true)).andReturn();
        var csrfCookie = bootstrap.getResponse().getCookie("__Host-VIRGO_CSRF");
        assertNotNull(csrfCookie);
        var token = bootstrap.getResponse().getContentAsString();
        mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", "invalido"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/sessao").cookie(csrfCookie).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/sessao").cookie(cookieSessao(), csrfCookie).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        mvc.perform(put("/api/perfil").cookie(cookieSessao(), csrfCookie).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        mvc.perform(post("/api/sessao/atividade").cookie(cookieSessao(), csrfCookie).header("X-XSRF-TOKEN", token))
                .andExpect(status().isOk());
        assertNull(bootstrap.getRequest().getSession(false));
    }

    @Test
    void outrasRotasContinuamBloqueadasAteImplementarAutorizacao() throws Exception {
        mvc.perform(get("/api/rodadas").cookie(cookieSessao())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/usuarios").cookie(cookieSessao())).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/env").cookie(cookieSessao())).andExpect(status().isForbidden());
        mvc.perform(get("/api/sessao").cookie(cookieSessao())).andExpect(status().isOk());
    }

    @Test
    void cookiesDeSessaoSaoProtegidosESemPersistenciaNoNavegador() {
        var cookie = SecurityConfig.cookieSessao(sessao.id());
        assertTrue(cookie.isSecure());
        assertTrue(cookie.isHttpOnly());
        assertEquals("Lax", cookie.getSameSite());
        assertEquals("/", cookie.getPath());
        assertNull(cookie.getDomain());
        assertTrue(cookie.getMaxAge().isNegative());
        assertEquals(Duration.ZERO, SecurityConfig.removerCookieSessao().getMaxAge());
    }

    private Cookie cookieSessao() {
        return new Cookie(SecurityConfig.COOKIE_SESSAO, sessao.id().toString());
    }

    @Configuration
    @EnableWebMvc
    @Import(SecurityConfig.class)
    static class Config {
        @Bean Clock clock() { return mock(Clock.class); }
        @Bean UsuarioRepository usuarios() { return mock(UsuarioRepository.class); }
        @Bean CredenciaisSessaoStore sessoes(Clock clock) { return new CredenciaisSessaoStore(clock); }
        @Bean RotasTeste rotasTeste() { return new RotasTeste(); }
    }

    @RestController
    static class RotasTeste {
        @GetMapping("/api/sessao/csrf")
        String csrf(HttpServletRequest request) {
            return ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken();
        }

        @GetMapping("/api/perfil")
        String perfil(Authentication authentication) {
            assertInstanceOf(SessaoVirgo.class, authentication.getPrincipal());
            assertNull(authentication.getCredentials());
            return String.join(",", authentication.getAuthorities().stream().map(Object::toString).toList());
        }

        @RequestMapping({"/api/sessao", "/api/sessao/atividade", "/api/rodadas", "/api/admin/usuarios", "/actuator/env"})
        String rota() { return "ok"; }

        @PutMapping("/api/perfil")
        String atualizarPerfil() { return "ok"; }
    }
}
