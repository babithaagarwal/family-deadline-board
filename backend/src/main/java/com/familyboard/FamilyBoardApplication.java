package com.familyboard;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;
@SpringBootApplication
@EnableScheduling
public class FamilyBoardApplication {
  public static void main(String[] args){ SpringApplication.run(FamilyBoardApplication.class,args); }
}
