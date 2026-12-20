package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/agent"
	"github.com/Fragmentaim/resume-review/internal/httpapi"
	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"

	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/joho/godotenv"
)

func main() {
	slog.SetDefault(slog.New(slog.NewJSONHandler(os.Stdout, nil)).With("service", "resume-review"))
	if err := run(); err != nil {
		slog.Error("服务启动失败", "error", err)
		os.Exit(1)
	}
}

func run() error {
	if err := godotenv.Load(); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if len(os.Getenv("SESSION_SECRET")) < 32 {
		return errors.New("SESSION_SECRET 至少需要 32 个字符")
	}
	dsn := os.Getenv("DATABASE_URL")
	if dsn == "" {
		return errors.New("请配置 DATABASE_URL")
	}
	ctx, shutdown := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer shutdown()
	flush, err := telemetry.Setup(ctx)
	if err != nil {
		return err
	}
	defer func() {
		final, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := flush(final); err != nil {
			slog.Error("OTLP flush failed", "error", err)
		}
	}()
	db, err := postgres.Open(dsn)
	if err != nil {
		return err
	}
	store, err := render.New(env("DATA_DIR", "data"), os.Getenv("CHROME_PATH"))
	if err != nil {
		return err
	}
	sender, err := account.NewSMTPCodeSender(os.Getenv("SMTP_ADDR"), os.Getenv("SMTP_EMAIL"), os.Getenv("SMTP_PASSWORD"))
	if err != nil {
		return err
	}
	accounts := account.New(db, os.Getenv("SESSION_SECRET"), sender)
	resumes := resume.New(db)
	mode := env("MODEL_MODE", "live")
	if mode != "live" && mode != "fixture" {
		return errors.New("MODEL_MODE 只支持 live 或 fixture")
	}
	engine, err := agent.New(ctx, store, agent.Config{
		Mode: mode, BaseURL: env("MODEL_BASE_URL", "https://sailm.cc/v1"), APIKey: os.Getenv("MODEL_API_KEY"),
		DefaultModel:    env("MODEL_NAME", "MiniMax-M3.1-Flash"),
		ReasoningEffort: os.Getenv("MODEL_REASONING_EFFORT"),
		RoleModels: map[string]string{
			workflow.Layout:   os.Getenv("MODEL_LAYOUT"),
			workflow.Content:  os.Getenv("MODEL_CONTENT"),
			workflow.Job:      os.Getenv("MODEL_JOB"),
			workflow.Revision: os.Getenv("MODEL_REVISION"),
		},
	})
	if err != nil {
		return err
	}
	var parser workflow.PageParser = ocr.Fixture{}
	if mode == "live" {
		parser, err = ocr.NewPaddle(os.Getenv("PADDLEOCR_ACCESS_TOKEN"))
		if err != nil {
			return err
		}
	}
	archive, err := telemetry.OpenArchive()
	if err != nil {
		return err
	}
	if archive != nil {
		defer func() {
			if err := archive.Close(); err != nil {
				slog.Error("SLS flush failed", "error", err)
			}
		}()
	}
	if id := os.Getenv("TEAM_VERSION_ID"); id != "" {
		if err := resumes.StartTeam(ctx, store, id, env("TEAM_BRIDGE_DIR", "/bridge"), env("TEAM_MODEL_URL", "https://api.deepseek.com/anthropic"), os.Getenv("MODEL_API_KEY")); err != nil {
			return err
		}
	}
	workflows := workflow.New(db, resumes, store, engine, parser, archive)
	workers, err := strconv.Atoi(env("WORKERS", "2"))
	if err != nil || workers < 1 || workers > 8 {
		return errors.New("WORKERS 应为 1–8 之间的整数")
	}
	secure, err := strconv.ParseBool(env("COOKIE_SECURE", "false"))
	if err != nil {
		return fmt.Errorf("COOKIE_SECURE: %w", err)
	}
	if err := workflows.Start(ctx, workers, os.Getenv("AMQP_URL"), shutdown); err != nil {
		return err
	}
	server := http.Server{Addr: env("HTTP_ADDR", "127.0.0.1:8080"), Handler: httpapi.New(accounts, resumes, workflows, store, archive, secure, env("WEB_DIR", "web/dist")),
		ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 40 * time.Second, IdleTimeout: 65 * time.Second, MaxHeaderBytes: 32 << 10}
	stop := make(chan struct{})
	go func() {
		defer close(stop)
		<-ctx.Done()
		timeout, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		_ = server.Shutdown(timeout)
	}()
	slog.Info("简历评审服务已启动", "address", server.Addr, "workers", workers, "modelMode", mode)
	err = server.ListenAndServe()
	if errors.Is(err, http.ErrServerClosed) {
		<-stop
		workflows.Wait()
		return nil
	}
	return err
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}
